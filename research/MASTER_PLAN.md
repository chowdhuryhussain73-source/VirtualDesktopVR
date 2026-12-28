# VirtualDesktopVR — Production Master Plan

_Date: 2026-12-28 | Status: **Awaiting User Approval ("Should I proceed?")**_

## Vision
Build a **production-ready 3-monitor Virtual Desktop VR** system:
- **PC Host (Windows 10/11):** Captures **1 physical monitor** (Phase 1) and adds **2 virtual monitors** = **3 monitors total** (Phase 2) via `VirtualDrivers/Virtual-Display-Driver` (MIT), packs them into a single GPU-accelerated **2×2 Texture Atlas** on Direct3D 11, encodes with **AMD AMF H.264 Ultra-Low-Latency** (zero CPU copy, RX 580 optimized), and streams over **USB (default)** or **5 GHz Wi-Fi**.
- **Mobile VR Client (Android):** Decodes the single hardware H.264 stream directly to an OpenGL `SurfaceTexture` (`MediaCodec`, zero CPU copy), renders **3 curved/angled virtual monitors side-by-side** in a dark minimalist VR workspace with smooth **3-DoF head tracking** (`Rotation Vector`), lens distortion & IPD calibration, and crisp text legibility.
- **Input:** Normal **PC mouse & keyboard** connected directly to Windows (zero latency!).

---

## Architecture Overview

```mermaid
flowchart LR
    M1["Physical Monitor 1 (1920x1080)"] --> DXGI["D3D11 DXGI Desktop Duplication"]
    M2["Virtual Monitor 2 (VDD, 1920x1080)"] --> DXGI
    M3["Virtual Monitor 3 (VDD, 1920x1080)"] --> DXGI
    DXGI --> ATLAS["Single GPU 2x2 Atlas (D3D11)"]
    ATLAS --> AMF["AMD AMF H.264 Ultra-Low-Latency (0 B-frames)"]
    AMF --> NET["USB (ADB Reverse) / 5 GHz LAN Stream"]
    NET --> DEC["Android MediaCodec Hardware Decoder"]
    DEC --> TEX["SurfaceTexture (ExternalOES Zero-Copy)"]
    TEX --> VR["Stereo VR Scene (3 Curved Monitors + 3-DoF Tracking)"]
```

---

## Phased Delivery Plan

### Phase 0 — Environment & Repo Setup (10–20 min)
1. Configure local git identity (`user.name`, `user.email`) and connect remote GitHub repository (`VirtualDesktopVR`).
2. **Decision Gate A (VR Client Engine):**
   - **Option 1 (Unity 6 URP):** User installs Unity 6 LTS (`6000.0.38+`) + Android Build Support (IL2CPP + ARM64) + Cardboard/OpenXR package.
   - **Option 2 (Native Kotlin + OpenGL ES 3.0 — Recommended Fast Track):** Uses already-installed Android SDK/NDK/Gradle 8.9 (builds immediately, ~200 KB APK, lowest latency & heat).
3. **Decision Gate B (Windows Host Toolchain):**
   - Install **Visual Studio Build Tools 2022 (C++ Desktop workload)** + **Windows SDK** + **CMake** (or **.NET 8 SDK** for the lightweight tray/GUI companion controller).

### Phase 1 — Production Single-Monitor Mirror MVP (Lowest Risk)
- **Windows Host (`host-windows/`):**
  - C++ native capture/encode engine (`DXGI Desktop Duplication` + `AMF H.264` zero-copy D3D11 pipeline, reusing patterns from MIT `uDesktopDuplication` + `GPUOpen AMF`).
  - Automatic fallback to **Windows Media Foundation H.264** (so it also works on NVIDIA/Intel PCs in production!).
  - Framed Annex-B H.264 server over **USB (`adb reverse`)** & **LAN TCP/UDP** with automatic IDR keyframe recovery + 120 Hz cursor metadata.
  - Clean System Tray / GUI control panel: Start/Stop, USB/Wi-Fi toggle, FPS (30/60), Bitrate (8–40 Mbps), Resolution (`1080p` / `1440p` / `4K`), live latency/FPS readout.
- **VR Client (`client-vr/`):**
  - Single curved floating monitor in VR stereo view (Left/Right eye with adjustable IPD, lens distortion, distance, curvature, brightness).
  - Direct hardware `MediaCodec` → `SurfaceTexture` → `ExternalOES` rendering (zero GC allocations in render loop!).
  - Smooth gimbal-safe 3-DoF head tracking + instant recenter hotkey/button.
- **Phase 1 Acceptance Test:** End-to-end mirror of current monitor at **60 FPS**, glass-to-glass latency **< 35 ms over USB**, legible 10pt code/text, 15-minute run with zero crashes or thermal throttling.

### Phase 2 — 3-Monitor Virtual Desktop (Core Differentiator)
- Integrate MIT **`VirtualDrivers/Virtual-Display-Driver`** setup wizard (one-click detect/install check + XML profile for **2 extra 1920×1080@60Hz virtual displays** alongside physical Monitor 1; clean disable/teardown on app exit so Windows never gets stuck with phantom screens!).
- Upgrade D3D11 compositor to **2×2 Texture Atlas** (`3840×2160` full clarity OR `1920×1080` compatibility mode for phones whose decoder maxes at 1080p).
- Upgrade VR Client to render **3 independently positioned curved monitor meshes** sampling the 3 atlas UV quadrants:
  - Left monitor (`yaw -34°`), Center primary (`yaw 0°`), Right monitor (`yaw +34°`).
  - Per-monitor crisp UV cropping (zero bleed borders using 2-pixel padding / `CLAMP_TO_EDGE`).
  - Quick layout presets: *Triple Curved*, *Stacked Ultrawide*, *Single Focus (zoom center)*.
- **Phase 2 Acceptance Test:** Open VS Code on Left, Browser on Center, Terminal/Docs on Right; move mouse seamlessly across all 3 screens while looking around in VR at stable **60 FPS**.

### Phase 3 — Production Polish & Hardening
- Auto-reconnect on USB replug or Wi-Fi drop; graceful IDR resync.
- Dynamic quality adaptation (bitrate & atlas scale) if network stalls or phone heats up.
- Optional **pass-through peek** toggle (briefly view your keyboard/desk without removing the headset!).
- Security: Pairing PIN / LAN session token (so strangers on the same Wi-Fi cannot view your desktop!).
- Installer & Release Packaging:
  - Windows: Inno Setup / MSIX single installer (Host + optional VDD driver step + firewall rule).
  - Android: Signed `arm64-v8a` Release APK/AAB (16 KB ELF aligned for Google Play).
- Telemetry HUD (toggleable): FPS, encode ms, network ms, decode ms, bitrate, dropped frames.

---

## Key Risks & Mitigations

| Risk | Mitigation |
| :--- | :--- |
| **RX 580 H.264 width cap (4096 px)** breaks `5760×1080` strip | Use **2×2 atlas (`3840×2160`)** — full 1080p × 3 inside hardware limit |
| **Mid-range phones reject `3840×2160` decode** | Auto-negotiate decoder `MediaCodecList` capabilities at handshake; fall back to `1920×1080` 2×2 or `2560×1440` atlas |
| **Blurry small text in VR** | Use high bitrate (20–35 Mbps over USB), crisp `4:4:4`-like text sharpening shader, larger angular FOV / curved screen close-up, and `Single Focus` zoom hotkey |
| **Windows stuck with virtual displays after crash** | Watchdog service / tray recovery button + clear uninstall toggle using VDD XML config |
| **License contamination (GPL-3.0)** | Strictly study-only for `moonlightvr`/`Sunshine`/`HyperXR`; only MIT code/patterns reused |

---

## Quick Decision Before Building (`Should I proceed?`)
Please confirm:
1. **VR Client Engine:** **Unity 6 URP** (requires installing Unity 6 Editor first) OR **Native Kotlin + OpenGL ES** (builds right now with zero downloads, smallest & fastest)?
2. **Windows Host Build:** Approve installing **VS Build Tools 2022 (C++ Desktop) + CMake** so we can build the zero-copy DXGI + RX 580 AMF encoder? (Or want to test Phase 1 first with **Sunshine** externally while building our custom host?)
3. **GitHub Upload:** Share how you'd like to authenticate (`gh` CLI install + login, or create repo & provide URL/token temporarily)?
