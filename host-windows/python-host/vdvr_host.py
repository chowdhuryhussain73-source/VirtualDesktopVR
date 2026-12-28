#!/usr/bin/env python3
"""
VirtualDesktopVR — Windows Desktop Host (Python Ready-to-Run Edition)

Speaks PROTOCOL.md (TCP port 9100):
  - Captures 1 physical monitor (Mirror) OR 3 monitors packed into a 2x2 Atlas.
  - Supports real virtual monitors created by VirtualDrivers/Virtual-Display-Driver.
  - If fewer than 3 physical/virtual monitors exist while in Triple mode, cleanly
    mirrors the available display into the 3 quadrants so the triple-monitor VR
    scene can be tested right away.
  - Streams crisp JPEG Atlas frames immediately (zero compiler needed) with live
    Windows cursor position telemetry (GetCursorPos) and PING/PONG RTT.
  - Includes one-click USB setup (`adb reverse tcp:9100 tcp:9100`) and optional PIN.
"""

from __future__ import annotations

import argparse
import ctypes
import io
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from typing import List, Optional, Tuple

MSG_CONFIG = 0x01
MSG_H264_NAL = 0x02
MSG_JPEG_FRAME = 0x03
MSG_CURSOR = 0x04
MSG_CLIENT_HELLO = 0x05
MSG_REQUEST_IDR = 0x06
MSG_PING = 0x07
MSG_PONG = 0x08
MSG_AUTH_ERROR = 0x09

HEADER_STRUCT = struct.Struct(">BBHII")
CURSOR_STRUCT = struct.Struct(">BBHHH")

DEFAULT_PORT = 9100


class _POINT(ctypes.Structure):
    _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]


def get_cursor_pos() -> Tuple[int, int]:
    if sys.platform != "win32":
        return 0, 0
    pt = _POINT()
    if ctypes.windll.user32.GetCursorPos(ctypes.byref(pt)):
        return int(pt.x), int(pt.y)
    return 0, 0


def get_local_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def pack_frame(msg_type: int, payload: bytes, flags: int = 0, pts_ms: int = 0) -> bytes:
    header = HEADER_STRUCT.pack(msg_type, flags, 0, len(payload), pts_ms & 0xFFFFFFFF)
    return header + payload


def recv_exact(sock: socket.socket, n: int) -> Optional[bytes]:
    buf = bytearray()
    while len(buf) < n:
        try:
            chunk = sock.recv(n - len(buf))
        except OSError:
            return None
        if not chunk:
            return None
        buf.extend(chunk)
    return bytes(buf)


def find_adb() -> Optional[str]:
    found = shutil.which("adb")
    if found:
        return found
    local_app = os.environ.get("LOCALAPPDATA", "")
    candidate = os.path.join(local_app, "Android", "Sdk", "platform-tools", "adb.exe")
    if os.path.isfile(candidate):
        return candidate
    return None


@dataclass
class HostConfig:
    host: str = "0.0.0.0"
    port: int = DEFAULT_PORT
    mode: str = "triple"  # "single" or "triple"
    fps: int = 30
    jpeg_quality: int = 86
    single_width: int = 1920
    single_height: int = 1080
    atlas_width: int = 2560
    atlas_height: int = 1440
    pin: str = ""


class DesktopStreamServer:
    def __init__(self, config: HostConfig, on_stats=None):
        self.config = config
        self.on_stats = on_stats
        self._stop_event = threading.Event()
        self._server_sock: Optional[socket.socket] = None
        self._accept_thread: Optional[threading.Thread] = None
        self._clients_lock = threading.Lock()
        self._clients: List[ClientSession] = []
        self._monitor_count: int = 1
        self._start_time = time.monotonic()

    def start(self) -> None:
        if self._accept_thread and self._accept_thread.is_alive():
            return
        self._stop_event.clear()
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind((self.config.host, self.config.port))
        srv.listen(4)
        srv.settimeout(0.5)
        self._server_sock = srv
        self._accept_thread = threading.Thread(target=self._accept_loop, daemon=True)
        self._accept_thread.start()
        self._emit_stats(fps=0.0, kbps=0.0, status="Listening")

    def stop(self) -> None:
        self._stop_event.set()
        if self._server_sock:
            try:
                self._server_sock.close()
            except OSError:
                pass
            self._server_sock = None
        with self._clients_lock:
            for c in list(self._clients):
                c.close()
            self._clients.clear()
        self._emit_stats(fps=0.0, kbps=0.0, status="Stopped")

    @property
    def is_running(self) -> bool:
        return not self._stop_event.is_set() and self._server_sock is not None

    def _accept_loop(self) -> None:
        while not self._stop_event.is_set():
            srv = self._server_sock
            if srv is None:
                break
            try:
                conn, addr = srv.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            session = ClientSession(conn, addr, self)
            with self._clients_lock:
                self._clients.append(session)
            session.start()

    def remove_client(self, session: "ClientSession") -> None:
        with self._clients_lock:
            if session in self._clients:
                self._clients.remove(session)
        self._emit_stats(fps=0.0, kbps=0.0, status="Listening")

    def _emit_stats(self, fps: float, kbps: float, status: str) -> None:
        if self.on_stats:
            with self._clients_lock:
                n_clients = len(self._clients)
            self.on_stats(fps, kbps, n_clients, self._monitor_count, status)

    def now_ms(self) -> int:
        return int((time.monotonic() - self._start_time) * 1000.0)


class ClientSession:
    def __init__(self, sock: socket.socket, addr: Tuple[str, int], server: DesktopStreamServer):
        self.sock = sock
        self.addr = addr
        self.server = server
        self._send_lock = threading.Lock()
        self._closed = threading.Event()
        self._tx_thread: Optional[threading.Thread] = None
        self._rx_thread: Optional[threading.Thread] = None
        self._cursor_thread: Optional[threading.Thread] = None
        self._authenticated = (server.config.pin.strip() == "")
        self._monitors_snapshot: List[dict] = []

    def start(self) -> None:
        self._rx_thread = threading.Thread(target=self._rx_loop, daemon=True)
        self._tx_thread = threading.Thread(target=self._video_loop, daemon=True)
        self._cursor_thread = threading.Thread(target=self._cursor_loop, daemon=True)
        self._rx_thread.start()
        self._tx_thread.start()
        self._cursor_thread.start()

    def close(self) -> None:
        if self._closed.is_set():
            return
        self._closed.set()
        try:
            self.sock.close()
        except OSError:
            pass
        self.server.remove_client(self)

    def _send(self, msg_type: int, payload: bytes, flags: int = 0) -> bool:
        if self._closed.is_set():
            return False
        data = pack_frame(msg_type, payload, flags, self.server.now_ms())
        try:
            with self._send_lock:
                self.sock.sendall(data)
            return True
        except OSError:
            self.close()
            return False

    def _rx_loop(self) -> None:
        while not self._closed.is_set():
            hdr = recv_exact(self.sock, HEADER_STRUCT.size)
            if not hdr:
                break
            msg_type, _flags, _res, length, _pts = HEADER_STRUCT.unpack(hdr)
            if length > 1024 * 1024:
                break
            payload = recv_exact(self.sock, length) if length > 0 else b""
            if payload is None:
                break
            if msg_type == MSG_CLIENT_HELLO:
                try:
                    info = json.loads(payload.decode("utf-8"))
                except Exception:
                    info = {}
                expected_pin = self.server.config.pin.strip()
                if expected_pin and str(info.get("pin", "")).strip() != expected_pin:
                    self._send(MSG_AUTH_ERROR, b"Invalid pairing PIN")
                    time.sleep(0.1)
                    break
                self._authenticated = True
                self._send_config()
            elif msg_type == MSG_PING:
                if len(payload) == 8:
                    self._send(MSG_PONG, payload)
        self.close()

    def _send_config(self) -> None:
        cfg = self.server.config
        is_triple = (cfg.mode == "triple")
        w = cfg.atlas_width if is_triple else cfg.single_width
        h = cfg.atlas_height if is_triple else cfg.single_height
        payload = json.dumps({
            "mode": "triple" if is_triple else "single",
            "codec": "jpeg",
            "atlasW": w,
            "atlasH": h,
            "monitors": 3 if is_triple else 1,
            "fps": cfg.fps,
            "pinRequired": bool(cfg.pin.strip()),
        }).encode("utf-8")
        self._send(MSG_CONFIG, payload)

    def _cursor_loop(self) -> None:
        while not self._closed.is_set():
            if not self._authenticated or not self._monitors_snapshot:
                time.sleep(0.05)
                continue
            cx, cy = get_cursor_pos()
            sent = False
            for idx, m in enumerate(self._monitors_snapshot[:3]):
                left, top = m["left"], m["top"]
                mw, mh = max(1, m["width"]), max(1, m["height"])
                if left <= cx < left + mw and top <= cy < top + mh:
                    xn = int(max(0.0, min(1.0, (cx - left) / mw)) * 65535)
                    yn = int(max(0.0, min(1.0, (cy - top) / mh)) * 65535)
                    self._send(MSG_CURSOR, CURSOR_STRUCT.pack(idx, 1, xn, yn, 0))
                    sent = True
                    break
            if not sent:
                self._send(MSG_CURSOR, CURSOR_STRUCT.pack(0, 0, 0, 0, 0))
            time.sleep(1.0 / 60.0)

    def _video_loop(self) -> None:
        try:
            import mss
            from PIL import Image
        except ImportError:
            self.server._emit_stats(0.0, 0.0, "Missing deps: pip install mss Pillow")
            self.close()
            return

        # Wait briefly for CLIENT_HELLO when PIN is enabled
        wait_deadline = time.monotonic() + 5.0
        while not self._authenticated and not self._closed.is_set() and time.monotonic() < wait_deadline:
            time.sleep(0.02)
        if not self._authenticated:
            self.close()
            return

        self._send_config()

        cfg = self.server.config
        frame_interval = 1.0 / max(1, cfg.fps)
        frames_sent = 0
        bytes_sent = 0
        stat_t0 = time.monotonic()

        with mss.mss() as sct:
            # sct.monitors[0] is the combined virtual desktop; [1..] are individual displays
            phys_monitors = sct.monitors[1:] or [sct.monitors[0]]
            self.server._monitor_count = len(phys_monitors)
            is_triple = (cfg.mode == "triple")

            if is_triple:
                # Select up to 3 monitors; duplicate primary if fewer than 3 attached
                slots = [phys_monitors[i] if i < len(phys_monitors) else phys_monitors[0] for i in range(3)]
                self._monitors_snapshot = slots
                qw = cfg.atlas_width // 2
                qh = cfg.atlas_height // 2
                atlas_img = Image.new("RGB", (cfg.atlas_width, cfg.atlas_height), (10, 14, 22))
                offsets = [(0, 0), (qw, 0), (0, qh)]
            else:
                self._monitors_snapshot = [phys_monitors[0]]
                atlas_img = None

            jpeg_buf = io.BytesIO()
            while not self._closed.is_set():
                t_start = time.monotonic()
                try:
                    if is_triple and atlas_img is not None:
                        cache = {}
                        for slot_idx, mon in enumerate(self._monitors_snapshot):
                            key = (mon["left"], mon["top"], mon["width"], mon["height"])
                            if key not in cache:
                                raw = sct.grab(mon)
                                img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
                                cache[key] = img.resize((qw, qh), Image.BILINEAR)
                            atlas_img.paste(cache[key], offsets[slot_idx])
                        out_img = atlas_img
                    else:
                        raw = sct.grab(self._monitors_snapshot[0])
                        img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
                        if img.width != cfg.single_width or img.height != cfg.single_height:
                            img = img.resize((cfg.single_width, cfg.single_height), Image.BILINEAR)
                        out_img = img

                    jpeg_buf.seek(0)
                    jpeg_buf.truncate(0)
                    out_img.save(jpeg_buf, format="JPEG", quality=cfg.jpeg_quality, subsampling=0, optimize=False)
                    payload = jpeg_buf.getvalue()
                except Exception as exc:
                    self.server._emit_stats(0.0, 0.0, f"Capture err: {exc}")
                    time.sleep(0.25)
                    continue

                if not self._send(MSG_JPEG_FRAME, payload, flags=1):
                    break

                frames_sent += 1
                bytes_sent += len(payload) + HEADER_STRUCT.size
                elapsed = time.monotonic() - stat_t0
                if elapsed >= 1.0:
                    fps = frames_sent / elapsed
                    kbps = (bytes_sent / 1024.0) / elapsed
                    self.server._emit_stats(fps, kbps, f"Streaming ({self.addr[0]})")
                    frames_sent = 0
                    bytes_sent = 0
                    stat_t0 = time.monotonic()

                sleep_s = frame_interval - (time.monotonic() - t_start)
                if sleep_s > 0.001:
                    time.sleep(sleep_s)

        self.close()


def run_gui() -> None:
    import tkinter as tk
    from tkinter import messagebox, ttk

    root = tk.Tk()
    root.title("VirtualDesktopVR — Windows Host")
    root.geometry("520x460")
    root.configure(bg="#0E1118")
    root.resizable(False, False)

    lan_ip = get_local_lan_ip()
    ffmpeg_ok = shutil.which("ffmpeg") is not None
    adb_path = find_adb()

    mode_var = tk.StringVar(value="triple")
    fps_var = tk.IntVar(value=30)
    qual_var = tk.IntVar(value=86)
    port_var = tk.IntVar(value=DEFAULT_PORT)
    pin_var = tk.StringVar(value="")
    status_var = tk.StringVar(value="Stopped")
    metrics_var = tk.StringVar(value="FPS: 0.0  |  Rate: 0 KB/s  |  Clients: 0  |  Monitors: -")

    server_ref: List[Optional[DesktopStreamServer]] = [None]

    def on_stats(fps: float, kbps: float, clients: int, monitors: int, status: str) -> None:
        def _apply() -> None:
            status_var.set(status)
            metrics_var.set(f"FPS: {fps:.1f}  |  Rate: {kbps:.0f} KB/s  |  Clients: {clients}  |  Monitors: {monitors}")
        root.after(0, _apply)

    def toggle_server() -> None:
        srv = server_ref[0]
        if srv and srv.is_running:
            srv.stop()
            server_ref[0] = None
            start_btn.configure(text="Start Server", bg="#2563EB")
            return
        cfg = HostConfig(
            port=int(port_var.get()),
            mode=mode_var.get(),
            fps=int(fps_var.get()),
            jpeg_quality=int(qual_var.get()),
            pin=pin_var.get().strip(),
        )
        new_srv = DesktopStreamServer(cfg, on_stats=on_stats)
        try:
            new_srv.start()
        except OSError as exc:
            messagebox.showerror("Port Error", f"Could not bind port {cfg.port}:\n{exc}")
            return
        server_ref[0] = new_srv
        start_btn.configure(text="Stop Server", bg="#DC2626")

    def setup_usb_reverse() -> None:
        adb = find_adb()
        if not adb:
            messagebox.showwarning("ADB Not Found", "Install Android platform-tools or plug in phone with USB debugging.")
            return
        port = int(port_var.get())
        try:
            res = subprocess.run([adb, "reverse", f"tcp:{port}", f"tcp:{port}"], capture_output=True, text=True, timeout=8)
            if res.returncode == 0:
                messagebox.showinfo("USB Ready", f"USB tunnel active!\nConnect the VR app to:\n127.0.0.1:{port}")
            else:
                messagebox.showerror("ADB Reverse Failed", res.stderr.strip() or res.stdout.strip() or "No phone connected?")
        except Exception as exc:
            messagebox.showerror("ADB Error", str(exc))

    def lbl(parent, text, fg="#E2E8F0", size=10, bold=False):
        return tk.Label(parent, text=text, bg="#0E1118", fg=fg,
                        font=("Segoe UI", size, "bold" if bold else "normal"))

    pad = {"padx": 18, "pady": 6}
    lbl(root, "VirtualDesktopVR Host", "#FFFFFF", 16, True).pack(anchor="w", padx=18, pady=(16, 2))
    lbl(root, f"Wi-Fi IP: {lan_ip}:{DEFAULT_PORT}   •   USB: 127.0.0.1:{DEFAULT_PORT}", "#60A5FA", 10).pack(anchor="w", padx=18, pady=(0, 8))

    form = tk.Frame(root, bg="#161B26", highlightbackground="#293245", highlightthickness=1)
    form.pack(fill="x", padx=18, pady=6)

    def frow(row_idx: int, title: str, widget_fn):
        tk.Label(form, text=title, bg="#161B26", fg="#CBD5E1", font=("Segoe UI", 10)).grid(row=row_idx, column=0, sticky="w", padx=14, pady=8)
        w = widget_fn(form)
        w.grid(row=row_idx, column=1, sticky="ew", padx=14, pady=8)

    form.columnconfigure(1, weight=1)
    frow(0, "Display Mode", lambda p: ttk.Combobox(p, textvariable=mode_var, values=["triple", "single"], state="readonly"))
    frow(1, "Target FPS", lambda p: tk.Scale(p, from_=15, to=60, orient="horizontal", variable=fps_var, bg="#161B26", fg="#FFFFFF", highlightthickness=0, troughcolor="#2B3447"))
    frow(2, "JPEG Quality", lambda p: tk.Scale(p, from_=50, to=95, orient="horizontal", variable=qual_var, bg="#161B26", fg="#FFFFFF", highlightthickness=0, troughcolor="#2B3447"))
    frow(3, "TCP Port", lambda p: tk.Entry(p, textvariable=port_var, bg="#0E1118", fg="#FFFFFF", insertbackground="#FFFFFF", relief="flat"))
    frow(4, "Pairing PIN (optional)", lambda p: tk.Entry(p, textvariable=pin_var, bg="#0E1118", fg="#FFFFFF", insertbackground="#FFFFFF", relief="flat"))

    btn_row = tk.Frame(root, bg="#0E1118")
    btn_row.pack(fill="x", padx=18, pady=12)
    start_btn = tk.Button(btn_row, text="Start Server", command=toggle_server, bg="#2563EB", fg="#FFFFFF",
                          font=("Segoe UI", 11, "bold"), relief="flat", height=2, cursor="hand2")
    start_btn.pack(side="left", fill="x", expand=True, padx=(0, 8))
    usb_btn = tk.Button(btn_row, text="Setup USB (adb)", command=setup_usb_reverse, bg="#1E293B", fg="#E2E8F0",
                        font=("Segoe UI", 10, "bold"), relief="flat", height=2, cursor="hand2")
    usb_btn.pack(side="left", fill="x", expand=True)

    lbl(root, "Engine: JPEG Atlas Ready  •  " + ("FFmpeg found (AMF ready)" if ffmpeg_ok else "FFmpeg not installed (optional for H.264 AMF)"), "#94A3B8", 9).pack(anchor="w", padx=18)
    lbl(root, "ADB: " + ("Detected" if adb_path else "Not found"), "#94A3B8", 9).pack(anchor="w", padx=18, pady=(0, 6))

    stat_box = tk.Frame(root, bg="#161B26", highlightbackground="#293245", highlightthickness=1)
    stat_box.pack(fill="x", padx=18, pady=(4, 12))
    tk.Label(stat_box, textvariable=status_var, bg="#161B26", fg="#4ADE80", font=("Segoe UI", 10, "bold")).pack(anchor="w", padx=12, pady=(8, 2))
    tk.Label(stat_box, textvariable=metrics_var, bg="#161B26", fg="#CBD5E1", font=("Consolas", 9)).pack(anchor="w", padx=12, pady=(0, 8))

    def on_close() -> None:
        if server_ref[0]:
            server_ref[0].stop()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)
    root.mainloop()


def main() -> None:
    parser = argparse.ArgumentParser(description="VirtualDesktopVR Windows Host")
    parser.add_argument("--headless", action="store_true", help="Run without GUI")
    parser.add_argument("--mode", choices=["single", "triple"], default="triple")
    parser.add_argument("--fps", type=int, default=30)
    parser.add_argument("--quality", type=int, default=78)
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    parser.add_argument("--pin", type=str, default="")
    args = parser.parse_args()

    if args.headless:
        cfg = HostConfig(mode=args.mode, fps=args.fps, jpeg_quality=args.quality, port=args.port, pin=args.pin)
        srv = DesktopStreamServer(
            cfg,
            on_stats=lambda fps, kbps, n, m, s: print(f"[{s}] fps={fps:.1f} rate={kbps:.0f}KB/s clients={n} monitors={m}", flush=True),
        )
        srv.start()
        print(f"Headless server listening on {get_local_lan_ip()}:{cfg.port} (mode={cfg.mode})")
        try:
            while True:
                time.sleep(1.0)
        except KeyboardInterrupt:
            srv.stop()
    else:
        run_gui()


if __name__ == "__main__":
    main()
