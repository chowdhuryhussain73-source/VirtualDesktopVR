# Mobile VR Client (`client-vr/`)

Planned modules (Phase 1 & Phase 2 — awaiting Master Plan approval & engine choice):
- `decoder/` — Android `MediaCodec` hardware H.264 decoder → `SurfaceTexture` (`ExternalOES`, zero CPU copy)
- `transport/` — USB (`adb reverse`) / LAN receiver + capability negotiation (`1080p` vs `4K` atlas) + auto-IDR recovery
- `scene/` — 1-monitor (Phase 1) and 3-monitor curved side-by-side VR workspace (Phase 2)
- `tracking/` — Gimbal-safe 3-DoF `Rotation Vector` head tracker + recenter + optional passthrough peek
- `ui/` — Calibration (IPD, lens distortion, distance, curvature, brightness), layout presets, and toggleable latency HUD
