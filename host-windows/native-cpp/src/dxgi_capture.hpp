#pragma once

#include <d3d11.h>
#include <dxgi1_2.h>
#include <vector>

struct CapturedMonitor {
    IDXGIOutputDuplication* duplication = nullptr;
    DXGI_OUTPUT_DESC desc{};
    UINT width = 0;
    UINT height = 0;
};

/**
 * Multi-monitor D3D11 DXGI Desktop Duplication capture engine.
 * Pattern adapted from MIT uDesktopDuplication (zero CPU readback).
 */
class DxgiMultiCapture {
public:
    DxgiMultiCapture() = default;
    ~DxgiMultiCapture();

    bool Initialize(int maxMonitors = 3);
    void Shutdown();

    ID3D11Device* Device() const { return device_; }
    ID3D11DeviceContext* Context() const { return context_; }
    ID3D11Texture2D* AtlasTexture() const { return atlasTex_; }
    int MonitorCount() const { return static_cast<int>(monitors_.size()); }

    /**
     * Updates the 2x2 GPU texture atlas (3840x2160) with all active monitors:
     *   TL (0,0) = Monitor 0 | TR (1920,0) = Monitor 1 | BL (0,1080) = Monitor 2
     */
    bool AcquireAndComposeAtlas(UINT timeoutMs = 5);

private:
    ID3D11Device* device_ = nullptr;
    ID3D11DeviceContext* context_ = nullptr;
    ID3D11Texture2D* atlasTex_ = nullptr;
    std::vector<CapturedMonitor> monitors_;
};
