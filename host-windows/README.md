# Windows Host (`host-windows/`)

Planned modules (Phase 1 & Phase 2 — awaiting Master Plan approval):
- `capture/` — DXGI Desktop Duplication multi-monitor capture (zero-copy D3D11)
- `atlas/` — 2×2 GPU texture atlas compositor (supports 1× `1920×1080` mirror & 3× `1920×1080` inside `3840×2160`)
- `encoder/` — AMD AMF H.264 ultra-low-latency (RX 580 optimized) + Windows Media Foundation fallback
- `vdd/` — `VirtualDrivers/Virtual-Display-Driver` (MIT) 3-monitor XML profile & clean teardown helper
- `transport/` — USB (`adb reverse`) & LAN TCP/UDP Annex-B NAL streamer + 120 Hz cursor metadata + PIN pairing
- `ui/` — Lightweight Windows system tray / control dashboard
