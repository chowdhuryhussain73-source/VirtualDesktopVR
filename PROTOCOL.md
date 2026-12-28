# VirtualDesktopVR — Wire Protocol (`v1`)

Transport: **TCP** on port `9100` (default **USB** via `adb reverse tcp:9100 tcp:9100`, or **5 GHz Wi-Fi** `<PC-IP>:9100`).

## Frame Format (Big-Endian 12-byte header)
```text
Offset  Size  Field
0       1     type      (uint8)
1       1     flags     (uint8)  bit 0 = KEYFRAME (IDR)
2       2     reserved  (uint16) 0
4       4     length    (uint32) payload byte count
8       4     ptsMs     (uint32) host timestamp (ms, wrapping)
12      N     payload   (length bytes)
```

## Message Types
| Type | Name | Direction | Payload |
| :--- | :--- | :--- | :--- |
| `0x01` | `CONFIG` | Host → Client | UTF-8 JSON: `{"mode":"single"\|"triple","codec":"h264"\|"jpeg","atlasW":int,"atlasH":int,"monitors":1\|3,"fps":int,"pinRequired":bool}` |
| `0x02` | `H264_NAL` | Host → Client | Raw Annex-B H.264 access unit (`SPS/PPS` prepended on keyframes) |
| `0x03` | `JPEG_FRAME` | Host → Client | Complete JPEG-encoded single monitor or 2×2 atlas frame |
| `0x04` | `CURSOR` | Host → Client | 8 bytes: `[monitorIdx:u8][visible:u8][xNorm:u16][yNorm:u16][reserved:u16]` (`0..65535` = `0.0..1.0`) |
| `0x05` | `CLIENT_HELLO` | Client → Host | UTF-8 JSON: `{"codec":"auto"\|"h264"\|"jpeg","maxW":int,"maxH":int,"pin":"..."}` |
| `0x06` | `REQUEST_IDR` | Client → Host | Empty (0 bytes) — triggers immediate keyframe / full frame |
| `0x07` | `PING` | Client → Host | 8 bytes client timestamp (`int64`) |
| `0x08` | `PONG` | Host → Client | Echoes the 8 bytes from `PING` (used for live RTT ms HUD) |
| `0x09` | `AUTH_ERROR` | Host → Client | UTF-8 error text (e.g., `"Invalid PIN"`) |

## 2×2 Atlas Layout (Triple-Monitor Mode)
To stay inside AMD RX 580 Polaris VCE 3.4's **4096 px** H.264 encode width limit while delivering crisp full-HD clarity per monitor:
- **Top-Left `(u: 0..0.5, v: 0..0.5)`** → Monitor 1 (Left Virtual Monitor)
- **Top-Right `(u: 0.5..1.0, v: 0..0.5)`** → Monitor 2 (Center Primary Monitor)
- **Bottom-Left `(u: 0..0.5, v: 0.5..1.0)`** → Monitor 3 (Right Virtual Monitor)
- **Bottom-Right `(u: 0.5..1.0, v: 0.5..1.0)`** → Reserved (future HUD/zoom)
