cmake_minimum_required(VERSION 3.20)
project(vdvr_native_host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Zero-copy Windows production host scaffold:
#   - D3D11 DXGI Desktop Duplication (multi-monitor, up to 3 outputs)
#   - 2x2 GPU texture atlas (3840x2160 fits inside RX 580 4096 px H.264 limit)
#   - AMD AMF H.264 Ultra-Low-Latency encoder (optional AMF SDK path)
#
# Build once VS Build Tools 2022 (C++ Desktop) + CMake are installed:
#   cmake -B build -G "Visual Studio 17 2022" -A x64 -DAMF_SDK_DIR="C:/AMF/amf/public"
#   cmake --build build --config Release

set(AMF_SDK_DIR "" CACHE PATH "Path to GPUOpen AMF public headers")

add_executable(vdvr_native_host
    src/main.cpp
    src/dxgi_capture.cpp
)

target_include_directories(vdvr_native_host PRIVATE src)
target_link_libraries(vdvr_native_host PRIVATE
    d3d11
    dxgi
    ws2_32
)

if(AMF_SDK_DIR AND EXISTS "${AMF_SDK_DIR}/include/core/Factory.h")
    message(STATUS "AMD AMF SDK found at ${AMF_SDK_DIR}")
    target_compile_definitions(vdvr_native_host PRIVATE VDVR_HAS_AMF=1)
    target_include_directories(vdvr_native_host PRIVATE "${AMF_SDK_DIR}/include")
endif()
