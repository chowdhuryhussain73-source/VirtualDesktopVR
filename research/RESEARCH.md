# VirtualDesktopVR — Deep Technical Research

_Date: 2026-12-28_

## 1. Local Toolchain & Hardware Audit (Verified)

| Component | Status | Notes |
| :--- | :--- | :--- |
| **PC CPU / RAM / GPU** | i7-3770 / 16 GB / **RX 580 4 GB** | Polaris GPU — has hardware **AMD AMF H.264/HEVC** (VCE 3.4) |
| **Git** | Installed (`2.56.1`) | Global `user.name` / `user.email` not yet configured |
| **GitHub CLI (`gh`)** | Not installed | Push via `gh auth login` or ephemeral PAT |
| **Unity Hub / Editor** | **Not found in standard dirs** | Unity Editor (6000.0 LTS + Android Build Support) must be installed if using Unity |
| **.NET SDK / CMake / MSVC (`cl`) / `ffmpeg`** | Not installed | Required to compile native Windows host (`host-windows/`) |
| **Android SDK / JDK 17 / NDK 28.2 / Gradle 8.9** | Installed & verified | Ready for zero-download Android builds (`minSdk 26`, `targetSdk 34+`) |
| **Python / Node.js** | Installed (`3.11.9` / `26.15.1`) | Useful for test scripts / signaling / tooling |

---

## 2. Open-Source Reference Repository Matrix

All reference repos are shallow-cloned locally into `draft/refs/` (**gitignored** to respect third-party repos and licenses).

| Repository | License | Stack | Why It Matters | Reuse Policy |
| :--- | :--- | :--- | :--- | :--- |
| **[VirtualDrivers/Virtual-Display-Driver](https://github.com/VirtualDrivers/Virtual-Display-Driver)** | **MIT** | C++ (`IddCx`) + C# WPF | Actively maintained Windows 10/11 virtual display driver; XML config (`<count>3</count>`), custom resolutions, 60–240 Hz, HDR, headless support | Safe to integrate / bundle installer (with MIT notice) |
| **[nomi-san/parsec-vdd](https://github.com/nomi-san/parsec-vdd)** | **MIT** | C++ / C# CLI | Lightweight wrapper for spawning/removing up to 16 virtual monitors programmatically | Safe to reuse API/CLI patterns |
| **[hecomi/uDesktopDuplication](https://github.com/hecomi/uDesktopDuplication)** | **MIT** | C++ (DXGI) + Unity C# | Canonical Unity DXGI Desktop Duplication plugin supporting multi-monitor (`\\.\DISPLAY1`, `\\.\DISPLAY2`, `\\.\DISPLAY3`) zero-copy textures | Safe to reuse DXGI capture patterns |
| **[LexZeon/VRization](https://github.com/LexZeon/VRization)** | **MIT** | Windows Host + Mobile Client | Purpose-built Windows-to-phone VR desktop streamer over **USB & LAN** with GPU capture, discovery, lens distortion & gyro tracking | Safe to reuse transport/architecture patterns |
| **[GPUOpen-LibrariesAndSDKs/AMF](https://github.com/GPUOpen-LibrariesAndSDKs/AMF)** | **MIT** | C++ | Official AMD Advanced Media Framework SDK — zero-copy `ID3D11Texture2D` → `AMFVideoEncoder_AVC_H264` (`ULTRA_LOW_LATENCY`) | Safe to use for RX 580 encoding |
| **[Consti10/LiveVideo10ms](https://github.com/Consti10/LiveVideo10ms)** | Open-source | C++ / JNI / `MediaCodec` | Sub-10ms Android hardware H.264 decoder blueprint (UDP/RTP → `MediaCodec` → `SurfaceTexture`) | Reference architecture |
| **[Florke64/moonlightvr](https://github.com/Florke64/moonlightvr)** | **GPL-3.0** | Java / Android / OpenGL | Fork of Moonlight Android adding stereo VR curved screen + Sunshine streaming | **Architecture/ideas ONLY** (do NOT copy code into MIT/proprietary app) |
| **[LizardByte/Sunshine](https://github.com/LizardByte/Sunshine)** | **GPL-3.0** | C++ | Production-grade game/desktop host (NVENC/AMF/QSV) | **Ideas/benchmarks ONLY** (or run externally as optional Phase-1 host!) |
| **[alvr-org/ALVR](https://github.com/alvr-org/ALVR)** | **MIT** | Rust + C++ | Industry-leading open-source low-latency PCVR streaming architecture | Reference for frame pacing & packet recovery |
| **[mt-VR/HyperXR](https://github.com/mt-VR/HyperXR)** | **GPL-3.0** | Kotlin / C++ / OpenXR | Phone-in-viewer MR multi-window UX inspiration | **Ideas ONLY** |

> **License Hygiene Rule:** Only **MIT** code/patterns may be adapted directly. **GPL-3.0** projects (`moonlightvr`, `Sunshine`, `HyperXR`) are strictly for architectural study & benchmarking — never copy-pasted.

---

## 3. Critical Hardware Discovery: RX 580 Multi-Monitor Encoding Limit

A **3-monitor** desktop of `3 × 1920×1080` laid horizontally is **`5760×1080`**.
- **Problem:** The **AMD RX 580 (Polaris VCE 3.4)** hardware H.264 encoder caps horizontal width at **4096 px** (4K). Encoding `5760×1080` as a single H.264 frame will **fail** or fall back to slow CPU software encoding (choking the i7-3770).
- **Recommended Production Architecture — Single-Atlas Hardware Pipeline:**
  - Pack all 3 monitors inside **one `3840×1080` (or `2×2` grid `3840×2160` / `2560×1440`)** GPU texture atlas on D3D11 using a lightweight HLSL/copy-subresource pass (`1280×1080` or `1280×720` per monitor, OR **3× 1920×1080 stacked as `2×2` = `3840×2160`** — FULL 1080p clarity per monitor inside RX 580's 4096×2160 budget!).
  - **2×2 Atlas Layout (`3840×2160`):**
    - Top-Left `(0, 0)` → **Monitor 1 (Left Virtual Monitor, `1920×1080`)**
    - Top-Right `(1920, 0)` → **Monitor 2 (Center Primary Monitor, `1920×1080`)**
    - Bottom-Left `(0, 1080)` → **Monitor 3 (Right Virtual Monitor, `1920×1080`)**
    - Bottom-Right `(1920, 1080)` → Unused / optional cursor zoom or HUD telemetry
  - **Why this wins overwhelmingly:**
    1. **1× AMF H.264/HEVC encoder instance** (zero GPU context switching overhead on RX 580).
    2. **1× Android `MediaCodec` hardware decoder** (every mid-range phone decodes 1× 1080p–4K stream smoothly; many fail with 3 simultaneous hardware decoders!).
    3. **Zero inter-monitor frame skew / desync** — mouse smoothly crosses between Monitor 1 ↔ 2 ↔ 3 in the exact same frame!
    4. **Lower network bandwidth & lower latency** than 3 separate streams.
  - **Fallback Mode for older phones** (max decoder `1920×1080`): dynamically switch atlas to `1920×1080` (`960×540` per monitor in 2×2) or single-monitor full `1920×1080` mirror mode!

---

## 4. Transport Strategy: USB (ADB Reverse) + 5 GHz Wi-Fi

| Transport | Latency | Bandwidth | Stability | Setup |
| :--- | :--- | :--- | :--- | :--- |
| **USB Cable (`adb reverse tcp:9100` / `AOA`)** | **~2–6 ms** | 100+ Mbps rock-solid | Zero jitter / zero Wi-Fi interference | Plug USB cable (recommended default for production!) |
| **5 GHz Wi-Fi (UDP + FEC / TCP fallback)** | ~12–25 ms | 30–80 Mbps | Router-dependent | Wireless convenience |

**Design:** Support **both** using the same packet framing:
- Control/Discovery channel (TCP/JSON): handshake, resolution negotiation, monitor count (`1` or `3`), bitrate, keyframe request (IDR).
- Video stream channel (raw Annex-B H.264 NAL units with 8-byte header: `frameId`, `ptsUs`, `flags`, `length`): runs over USB TCP (zero packet loss) or LAN UDP (low latency with automatic IDR recovery on loss).
- **Cursor overlay:** Capture hardware cursor position + shape via `DXGI_OUTDUPL_FRAME_INFO` and send tiny 12-byte cursor packets at 120 Hz so cursor movement feels instant even during video decode!
- **Mouse & Keyboard:** Stay plugged directly into the Windows PC (zero input latency, native OS support, 100% compatibility with games & shortcuts!).

---

## 5. VR Client Engine Trade-off: Unity 6 vs Native Android (Kotlin + GLES)

| Criterion | **Unity 6 (URP)** | **Native Kotlin + OpenGL ES 3.0 + `MediaCodec`** |
| :--- | :--- | :--- |
| **Already installed on this PC?** | **No** (Unity Editor + Android module ~6–10 GB download required) | **Yes** (builds today in ~60s) |
| **APK Size** | ~30–60 MB | **~150–400 KB** |
| **H.264 → GPU Texture latency** | Needs native Java/C++ bridge (`SurfaceTexture` + `ExternalOES` plugin) | **Direct zero-copy `MediaCodec` → `SurfaceTexture` → GLES** |
| **3D VR Environment (skybox, curved monitors, desk, lighting)** | Much faster & richer visually | Simple curved quads / skybox in GLSL |
| **Google Play 16 KB alignment & thermal efficiency** | Heavier RAM/battery; needs Unity 6000.0.38+ | Ultra-light, lowest phone heat & battery drain |
| **Best Recommendation** | Choose Unity if you want rich 3D rooms/UI & plan to install Unity 6 Editor anyway | Choose Native Kotlin/GLES if you want **fastest, lowest-latency, coolest-running production MVP immediately** |
