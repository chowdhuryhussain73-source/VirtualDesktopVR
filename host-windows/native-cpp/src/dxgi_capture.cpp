#include "dxgi_capture.hpp"

DxgiMultiCapture::~DxgiMultiCapture() {
    Shutdown();
}

bool DxgiMultiCapture::Initialize(int maxMonitors) {
    UINT flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT;
    D3D_FEATURE_LEVEL fl;
    HRESULT hr = D3D11CreateDevice(
        nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, flags,
        nullptr, 0, D3D11_SDK_VERSION, &device_, &fl, &context_
    );
    if (FAILED(hr)) return false;

    IDXGIDevice* dxgiDevice = nullptr;
    hr = device_->QueryInterface(__uuidof(IDXGIDevice), reinterpret_cast<void**>(&dxgiDevice));
    if (FAILED(hr)) return false;

    IDXGIAdapter* adapter = nullptr;
    hr = dxgiDevice->GetAdapter(&adapter);
    dxgiDevice->Release();
    if (FAILED(hr)) return false;

    for (UINT i = 0; static_cast<int>(monitors_.size()) < maxMonitors; ++i) {
        IDXGIOutput* output = nullptr;
        if (adapter->EnumOutputs(i, &output) == DXGI_ERROR_NOT_FOUND) break;

        IDXGIOutput1* output1 = nullptr;
        if (SUCCEEDED(output->QueryInterface(__uuidof(IDXGIOutput1), reinterpret_cast<void**>(&output1)))) {
            CapturedMonitor m{};
            output->GetDesc(&m.desc);
            m.width = static_cast<UINT>(m.desc.DesktopCoordinates.right - m.desc.DesktopCoordinates.left);
            m.height = static_cast<UINT>(m.desc.DesktopCoordinates.bottom - m.desc.DesktopCoordinates.top);
            if (SUCCEEDED(output1->DuplicateOutput(device_, &m.duplication))) {
                monitors_.push_back(m);
            }
            output1->Release();
        }
        output->Release();
    }
    adapter->Release();

    if (monitors_.empty()) return false;

    // 2x2 atlas fits 3x 1920x1080 monitors inside RX 580 VCE 3.4 max width (4096 px)
    D3D11_TEXTURE2D_DESC td{};
    td.Width = 3840;
    td.Height = 2160;
    td.MipLevels = 1;
    td.ArraySize = 1;
    td.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    td.SampleDesc.Count = 1;
    td.Usage = D3D11_USAGE_DEFAULT;
    td.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
    return SUCCEEDED(device_->CreateTexture2D(&td, nullptr, &atlasTex_));
}

bool DxgiMultiCapture::AcquireAndComposeAtlas(UINT timeoutMs) {
    static const UINT dstX[3] = {0, 1920, 0};
    static const UINT dstY[3] = {0, 0, 1080};
    bool anyUpdated = false;

    for (size_t i = 0; i < monitors_.size() && i < 3; ++i) {
        auto& m = monitors_[i];
        IDXGIResource* res = nullptr;
        DXGI_OUTDUPL_FRAME_INFO info{};
        HRESULT hr = m.duplication->AcquireNextFrame(timeoutMs, &info, &res);
        if (hr == DXGI_ERROR_WAIT_TIMEOUT) continue;
        if (FAILED(hr)) continue;

        ID3D11Texture2D* tex = nullptr;
        if (SUCCEEDED(res->QueryInterface(__uuidof(ID3D11Texture2D), reinterpret_cast<void**>(&tex)))) {
            D3D11_BOX box{0, 0, 0, m.width < 1920 ? m.width : 1920, m.height < 1080 ? m.height : 1080, 1};
            context_->CopySubresourceRegion(atlasTex_, 0, dstX[i], dstY[i], 0, tex, 0, &box);
            tex->Release();
            anyUpdated = true;
        }
        res->Release();
        m.duplication->ReleaseFrame();
    }
    return anyUpdated;
}

void DxgiMultiCapture::Shutdown() {
    for (auto& m : monitors_) {
        if (m.duplication) {
            m.duplication->Release();
            m.duplication = nullptr;
        }
    }
    monitors_.clear();
    if (atlasTex_) { atlasTex_->Release(); atlasTex_ = nullptr; }
    if (context_) { context_->Release(); context_ = nullptr; }
    if (device_) { device_->Release(); device_ = nullptr; }
}
