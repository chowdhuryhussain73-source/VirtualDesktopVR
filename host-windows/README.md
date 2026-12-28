# Windows Host Setup Guide

This folder contains **two complementary host implementations** speaking the exact same `PROTOCOL.md` wire protocol (`TCP 9100`):

1. **`python-host/` — Ready-to-Run Windows Host (Works Today)**
   - Uses Python 3.11 + `tkinter` dark GUI dashboard + `mss` + `Pillow`.
   - Captures **1 physical monitor** (Mirror) OR **3 monitors packed into a 2×2 Atlas** (supports real virtual monitors via `Virtual-Display-Driver` **or** simulated 3-view split of your primary desktop when only 1 monitor is attached so you can test the triple-monitor VR workspace immediately!).
   - Streams `JPEG_FRAME` out-of-the-box (works on any PC with zero C++ compiler), AND automatically upgrades to **AMD AMF H.264 (`h264_amf`)** if `ffmpeg` is installed on `PATH`!
   - One-click **USB (`adb reverse tcp:9100 tcp:9100`)** button + live FPS / KB/s / client status + optional pairing PIN.
   - Launch: double-click `start_host.bat`.

2. **`native-cpp/` — Zero-Copy Production Host Blueprint (D3D11 DXGI + RX 580 AMF)**
   - Clean CMake + C++17 architecture using `DXGI Desktop Duplication` + `AMFVideoEncoder_AVC_H264` (`ULTRA_LOW_LATENCY`, 0 B-frames, zero CPU readback) + 2×2 D3D11 GPU atlas.
   - Compile once **Visual Studio Build Tools 2022 (C++ Desktop)** + **CMake** + **AMD AMF SDK headers** are installed.

3. **`vdd/` — 3-Monitor Virtual Display Config**
   - `vdd_3monitor_1080p.xml` for MIT `VirtualDrivers/Virtual-Display-Driver` (`<count>2</count>` extra virtual `1920×1080@60Hz` displays + your 1 physical monitor = **3 monitors**).
