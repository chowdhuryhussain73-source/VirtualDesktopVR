#include <iostream>
#include "dxgi_capture.hpp"

int main() {
    std::cout << "VirtualDesktopVR Native DXGI + AMF Host Scaffold\n";
    DxgiMultiCapture capture;
    if (!capture.Initialize(3)) {
        std::cerr << "Failed to initialize DXGI Desktop Duplication.\n";
        return 1;
    }
    std::cout << "Initialized " << capture.MonitorCount() << " monitor(s) into 3840x2160 2x2 GPU atlas.\n";
#ifdef VDVR_HAS_AMF
    std::cout << "AMD AMF SDK enabled: ready to bind ID3D11Texture2D -> AMFVideoEncoder_AVC_H264.\n";
#else
    std::cout << "Tip: pass -DAMF_SDK_DIR=<GPUOpen/AMF/amf/public> to enable RX 580 AMF H.264.\n";
#endif
    capture.Shutdown();
    return 0;
}
