# Mobile VR Client (`client-vr/` — `com.vdvr.client`)

Lightweight Android **Virtual Desktop VR** client built with pure **Kotlin + OpenGL ES 2.0 + `MediaCodec`** (zero AndroidX/Compose bloat, tiny release APK).

## Features
- **3-Monitor Curved VR Workspace:** `Triple Curved` (`-40°`, `0°`, `+40°`), `Focus Center`, and `Single Mirror` layout presets.
- **2×2 Atlas Support:** Samples the 3 quadrants of the host's `2×2` atlas with inset UV cropping (zero bleed borders).
- **Dual Video Pipeline:**
  - **Zero-copy H.264 (`MediaCodec` → `SurfaceTexture` → `ExternalOES`)** for future native AMF / FFmpeg H.264 streams.
  - **JPEG Atlas mode** ready out-of-the-box with `host-windows/python-host/vdvr_host.py`.
- **Live PC Cursor Overlay:** Tracks `CURSOR` packets (60 Hz) onto the exact monitor UV position.
- **3-DoF Head Tracking + Stereo VR:** Gimbal-safe `Rotation Vector` tracking, instant `Recenter`, adjustable IPD, screen distance, curvature, and brightness.
- **Remote/Gamepad Shortcuts:** `Menu`/`X` = Layout preset, `Y` = VR/2D stereo toggle, `Home` = Recenter, `Vol −/+` = Distance/Zoom, `Back` = HUD / Drawer.

## APKs
- Release: `app/build/outputs/apk/release/app-release.apk`
- Debug: `app/build/outputs/apk/debug/app-debug.apk`

## Install
```powershell
adb install -r "D:\Github\VirtualDesktopVR\client-vr\app\build\outputs\apk\release\app-release.apk"
adb reverse tcp:9100 tcp:9100
```
Then open **Virtual Desktop VR** on the phone and tap **Connect to Windows Desktop** (`127.0.0.1:9100` for USB, or your PC's Wi-Fi IP).
