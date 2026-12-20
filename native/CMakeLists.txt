cmake_minimum_required(VERSION 3.18)
project(vbam_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# 默认取 submodule（git submodule update --init --recursive）；
# Android Studio 里由 app/build.gradle.kts 传入，桌面上可手动 -DVBAM_SRC=...
set(VBAM_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../third_party/visualboyadvance-m" CACHE PATH "visualboyadvance-m 源码根目录")
if(NOT EXISTS "${VBAM_SRC}/src/core/base/system.h")
    message(FATAL_ERROR "VBAM_SRC 不是 VBA-M 源码目录: ${VBAM_SRC}")
endif()

message(STATUS "VBA-M core: ${VBAM_SRC}")

# ---------------------------------------------------------------------------
# 核心（只编模拟器本体，不含 wx / Qt / SDL / libretro 前端）
# 文件清单与 src/libretro/CMakeLists.txt 的 wx-free 构建一致。
# ---------------------------------------------------------------------------
set(VBAM_CORE_DIR ${VBAM_SRC}/src)

set(VBAM_CORE_SOURCES
    # 采用官方「无 wx」配置（与 libretro 核心同一套文件层），
    # 因此不需要 fex/7z/unrar，也就不需要 bzip2。
    ${VBAM_CORE_DIR}/core/base/file_util_common.cpp
    ${VBAM_CORE_DIR}/core/base/file_util_libretro.cpp
    ${VBAM_CORE_DIR}/core/base/internal/memgzio.c
    ${VBAM_CORE_DIR}/core/base/null_sound_driver.cpp
    ${VBAM_CORE_DIR}/core/base/version.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/gb_link_stubs.cpp
    ${VBAM_CORE_DIR}/core/base/system.cpp
    ${VBAM_CORE_DIR}/core/base/patch.cpp

    ${VBAM_CORE_DIR}/core/apu/Gb_Oscs.cpp
    ${VBAM_CORE_DIR}/core/apu/Gb_Apu_State.cpp
    ${VBAM_CORE_DIR}/core/apu/Blip_Buffer.cpp
    ${VBAM_CORE_DIR}/core/apu/Multi_Buffer.cpp
    ${VBAM_CORE_DIR}/core/apu/Effects_Buffer.cpp
    ${VBAM_CORE_DIR}/core/apu/Gb_Apu.cpp

    ${VBAM_CORE_DIR}/core/gba/gba.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaScheduler.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMgbaLog.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaCheats.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaCheatSearch.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaCpuArm.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaCpuArmDis.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaCpuThumb.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaEeprom.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaFlash.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaGfx.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaGlobals.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode0.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode1.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode2.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode3.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode4.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaMode5.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaPrint.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaRtc.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaSound.cpp
    ${VBAM_CORE_DIR}/core/gba/gbaLink.cpp
    ${VBAM_CORE_DIR}/core/gba/linkButtons.cpp
    ${VBAM_CORE_DIR}/core/gba/internal/gbaLinkStream.cpp
    ${VBAM_CORE_DIR}/core/gba/internal/gbaSockClient.cpp
    ${VBAM_CORE_DIR}/core/gba/linkUpnp.cpp
    ${VBAM_CORE_DIR}/core/gba/debugger-expr-lex.cpp
    ${VBAM_CORE_DIR}/core/gba/debugger-expr-yacc.cpp
    ${VBAM_CORE_DIR}/core/gba/internal/gbaBios.cpp
    ${VBAM_CORE_DIR}/core/gba/internal/gbaEreader.cpp
    ${VBAM_CORE_DIR}/core/gba/internal/gbaSram.cpp

    ${VBAM_CORE_DIR}/core/gb/gb.cpp
    ${VBAM_CORE_DIR}/core/gb/gbPowerOn.cpp
    ${VBAM_CORE_DIR}/core/gb/gbCartData.cpp
    ${VBAM_CORE_DIR}/core/gb/gbCheats.cpp
    ${VBAM_CORE_DIR}/core/gb/gbDis.cpp
    ${VBAM_CORE_DIR}/core/gb/gbGfx.cpp
    ${VBAM_CORE_DIR}/core/gb/gbGlobals.cpp
    ${VBAM_CORE_DIR}/core/gb/gbMemory.cpp
    ${VBAM_CORE_DIR}/core/gb/gbSGB.cpp
    ${VBAM_CORE_DIR}/core/gb/gbSound.cpp

    # 色彩/滤镜（新版「色彩校正」就在 filters_agb 里）
    ${VBAM_CORE_DIR}/components/filters_agb/filters_agb.cpp
    ${VBAM_CORE_DIR}/components/filters_cgb/filters_cgb.cpp

)

# 核心的 version.cpp 要 core/base/version_gen.h，官方由 CMake 从 .in 生成，这里照做。
set(VBAM_VERSION "2.7-native")
set(VBAM_VERSION_RELEASE 1)
set(VBAM_REVISION "")
set(VBAM_WIN_VERSION "2,7,0,0")
configure_file(${VBAM_CORE_DIR}/core/base/version_gen.h.in
    ${CMAKE_CURRENT_BINARY_DIR}/gen/core/base/version_gen.h @ONLY)

# fork 里的 SFML 头文件按 "../../SFML/Network/..." 相对引用（大小写敏感的文件系统上需要
# sfml/SFML 指向 include/SFML 的链接）；上游仓库没有这个链接，构建时补上，不放仓库里。
if(NOT EXISTS ${VBAM_SRC}/third_party/sfml/SFML)
    execute_process(COMMAND ${CMAKE_COMMAND} -E create_symlink
        include/SFML ${VBAM_SRC}/third_party/sfml/SFML)
endif()

# fork 里的 gbaLink.cpp 依赖补丁版 SFML 的 Network/System 子集，这里只编用得上的翻译单元。
set(SFML_DIR ${VBAM_SRC}/third_party/sfml/src/SFML)
set(VBAM_SFML_SOURCES
    ${SFML_DIR}/Network/Socket.cpp
    ${SFML_DIR}/Network/TcpSocket.cpp
    ${SFML_DIR}/Network/TcpListener.cpp
    ${SFML_DIR}/Network/SocketSelector.cpp
    ${SFML_DIR}/Network/IpAddress.cpp
    ${SFML_DIR}/Network/Packet.cpp
    ${SFML_DIR}/Network/Http.cpp
    ${SFML_DIR}/Network/Ftp.cpp
    ${SFML_DIR}/System/Clock.cpp
    ${SFML_DIR}/System/Sleep.cpp
    ${SFML_DIR}/System/Err.cpp
    ${SFML_DIR}/System/String.cpp
    ${SFML_DIR}/System/Utils.cpp
    ${SFML_DIR}/System/Unix/SleepImpl.cpp
    ${SFML_DIR}/Network/Unix/SocketImpl.cpp
)

add_library(vbamcore STATIC ${VBAM_CORE_SOURCES} ${VBAM_SFML_SOURCES})

# 联机代码（gbaLink.cpp）用 fork 里打过补丁的 SFML：头文件按 ../../SFML/... 相对引用，
# 且 TcpSocket.hpp 引的是 nonstd/optional.hpp，所以两个目录都要进 include path。
target_include_directories(vbamcore PUBLIC ${VBAM_SRC} ${VBAM_SRC}/src ${VBAM_SRC}/third_party/include
    ${VBAM_SRC}/third_party/include/stb ${VBAM_SRC}/third_party/include/nonstd
    ${VBAM_SRC}/third_party/sfml/include ${CMAKE_CURRENT_SOURCE_DIR}/shim ${CMAKE_CURRENT_BINARY_DIR}/gen)
target_compile_definitions(vbamcore PUBLIC
    __LIBRETRO__
    FINAL_VERSION
    C_CORE
    NO_DEBUGGER
    NO_PNG
    AFFINE_BG_UNIFIED
    VBAM_VERSION="2.2.3-native"
)
# 大数组/热循环，开 O2 以上；release 时用 -O3
target_compile_options(vbamcore PRIVATE -O3 -include stdarg.h)

# ---------------------------------------------------------------------------
# 主机层 + 前端
# ---------------------------------------------------------------------------
add_library(vbamhost STATIC host.cpp engine.cpp)
target_link_libraries(vbamhost PUBLIC vbamcore)
# zlib 由 NDK/系统提供；核心的状态压缩、gzip 存档都靠它
target_link_libraries(vbamcore PUBLIC z)

if(ANDROID)
    add_library(vbamcore_jni SHARED jni_bridge.cpp android_audio.cpp)
    target_link_libraries(vbamcore_jni PRIVATE vbamhost z android log aaudio)
    set_target_properties(vbamcore_jni PROPERTIES OUTPUT_NAME "vbamcore")
else()
    find_package(ZLIB REQUIRED)
    add_executable(vbamcli cli_main.cpp)
    target_link_libraries(vbamcli PRIVATE vbamhost ZLIB::ZLIB)
endif()
