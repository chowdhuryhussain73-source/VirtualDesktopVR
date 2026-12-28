# VirtualDesktopVR — Multi-Monitor Windows-to-Phone VR Desktop

A production-oriented **3-monitor Virtual Desktop VR** system designed for normal **Windows mouse & keyboard** use while viewing up to **three virtual monitors** inside an Android VR headset.

> **Status:** Research & Master Plan phase complete (awaiting approval before implementation).

## Folder Structure

| Folder | Purpose |
| :--- | :--- |
| [research/RESEARCH.md](research/RESEARCH.md) | Deep open-source repo audit, license matrix, RX 580 encoder limits, and toolchain audit |
| [research/MASTER_PLAN.md](research/MASTER_PLAN.md) | Phased production roadmap (Phase 0 → Phase 3), architecture, risks, and decision gates |
| `draft/refs/` | Local shallow clones of reference repos (**gitignored** — not uploaded to GitHub) |
| [host-windows/](host-windows/README.md) | Windows Host App (DXGI capture + Virtual Display Driver + AMF H.264 encoder + USB/LAN stream) |
| [client-vr/](client-vr/README.md) | Mobile VR Client App (Unity 6 URP or Native Android OpenGL ES + `MediaCodec` + 3-monitor curved VR scene) |

## Target Hardware Profile (Current Dev PC)
- **CPU:** Intel Core i7-3770 (4C/8T)
- **RAM:** 16 GB DDR3
- **GPU:** AMD Radeon RX 580 4 GB (Polaris VCE 3.4 — **AMF H.264 hardware encode**, max width **4096 px**)
- **Android Toolchain:** JDK 17, Android SDK (Platforms 35/36/37), NDK 28.2, Gradle 8.9, `adb` 37.0.3
