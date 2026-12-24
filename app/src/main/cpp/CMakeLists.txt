cmake_minimum_required(VERSION 3.22.1)

project(Orion)

set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O2 -Wno-unused-function -Wimplicit-function-declaration")

add_subdirectory(OpenXR-SDK)
add_subdirectory(adrenotools)
add_subdirectory(thirdparty/dxbc)

# WFG (MIT): Vulkan compute Dense Inverse Search frame generator (from Bannerlator)
add_library(wfg STATIC
        wfg/vkr_dis.c
)
target_include_directories(wfg PRIVATE wfg wfg/gen)
target_compile_options(wfg PRIVATE -O2 -fvisibility=hidden -Wno-unused-parameter)
target_link_libraries(wfg PRIVATE log m)

# Win-FG Native (MIT) + LSFG Native (GPL-3.0-or-later) + WFG wrapper (C++17, matching dxbc/Bannerlator)
add_library(ext_fg STATIC
        wfg/wfg_engine.cpp
        winfg/framegen.cpp
        winfg/winfg_engine.cpp
        winfg/winfg_vkd.cpp
        lsfg/lsfg_alpha.cpp
        lsfg/lsfg_beta.cpp
        lsfg/lsfg_chain.cpp
        lsfg/lsfg_common.cpp
        lsfg/lsfg_delta.cpp
        lsfg/lsfg_dll.cpp
        lsfg/lsfg_dxbc.cpp
        lsfg/lsfg_engine.cpp
        lsfg/lsfg_gamma.cpp
        lsfg/lsfg_generate.cpp
        lsfg/lsfg_governor.cpp
        lsfg/lsfg_mipmaps.cpp
        lsfg/lsfg_pacer.cpp
        lsfg/lsfg_probe.cpp
        lsfg/lsfg_shaders.cpp
        lsfg/lsfg_vkd.cpp
)
target_include_directories(ext_fg PRIVATE wfg winfg lsfg)
target_compile_features(ext_fg PRIVATE cxx_std_17)
target_compile_options(ext_fg PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(ext_fg PUBLIC dxbc wfg PRIVATE android log dl atomic)

# ZeroFG: the Vulkan compute frame generator (Apache-2.0 OR GPL-2.0-or-later), with Orion's changes for Vulkan 1.1 drivers
# (see zerofg/ATTRIBUTION.md and docs/framegen). Its shaders are the SPIR-V 1.3 set in zerofg/shaders/prebuilt/rc3.
add_library(zerofg STATIC
        zerofg/src/zerofg.cc
        zerofg/src/df/df_context.cc
        zerofg/src/rc7/rc7_context.cc
        zerofg/src/hud/hud_layer.cc
)
target_include_directories(zerofg PUBLIC zerofg/include PRIVATE zerofg/src zerofg/shaders/prebuilt/rc3)
target_compile_features(zerofg PUBLIC cxx_std_20)
target_compile_options(zerofg PRIVATE -O2 -fvisibility=hidden)

# Add Winlator shared library
add_library(orion SHARED
        xr/engine.c
        xr/framebuffer.c
        xr/input.c
        xr/main.c
        xr/math.c
        xr/renderer.c
        orion/cpu_map.c
        orion/drawable.c
        orion/gpu_image.c
        orion/sysvshared_memory.c
        orion/xconnector_epoll.c
        orion/xinput_stream.c
        orion/xoutput_stream.c
        orion/arrays.c
        orion/perfboost.c
        orion/rambooster.cpp
        orion/mali_counters.cpp
        orion/kgsl_busy.cpp
        orion/accel_probe.cpp
        orion/framegen_selftest.cpp
        orion/framegen_device.cpp
        orion/renderer/frame_gen.cpp
        orion/vulkan.c
        orion/renderer/egl.cpp
        orion/pulse_tap.cpp
        orion/renderer/renderer_jni.cpp
        orion/renderer/shader.cpp
        orion/renderer/window.cpp
        orion/renderer/cursor.cpp
        orion/renderer/xform.cpp
        orion/renderer/view_transformation.cpp
        lsfg/lsfg_jni.cpp
)

target_compile_options(orion PRIVATE -Wall -Wextra)
target_include_directories(orion PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} orion/renderer orion/include zerofg/shaders/prebuilt/rc3)

target_link_libraries(orion
        log
        android
        jnigraphics
        openxr_loader
        aaudio
        EGL
        GLESv2
        GLESv3
        adrenotools
        vulkan
        zerofg
        ext_fg
        dxbc
        wfg
        dl
        atomic
)

# Fake evdev devices for controller emulation (loaded via LD_PRELOAD into the guest)
add_library(fakeinput SHARED
        orion/fakeinput.cpp
)

target_compile_options(fakeinput PRIVATE -Wall -Wextra -fvisibility=hidden)

target_link_libraries(fakeinput
        log
        dl
)

# A cache for directory reads on Android shared storage (FUSE), loaded with LD_PRELOAD into the guest: a case-insensitive or missing-name lookup of Wine reads the whole directory,
# which costs tens of milliseconds a time through the storage daemon (DIRSHIM_OFF=1 turns it off)
add_library(dirshim SHARED
        orion/dirshim.c
)

target_link_libraries(dirshim
        dl
)

# Force SSBS (CPU speed fix): keeps speculative-store fast path enabled for arm64ec threads via LD_PRELOAD
add_library(force_ssbs SHARED
        orion/force_ssbs.c
)

target_compile_options(force_ssbs PRIVATE -Wall -Wextra -fvisibility=hidden)

target_link_libraries(force_ssbs
        dl
)

# AAudio output tap for in-game recording with DirectAudio (loaded via LD_PRELOAD into the guest)
add_library(audiotap SHARED
        orion/audiotap.cpp
)

target_compile_options(audiotap PRIVATE -Wall -Wextra -fvisibility=hidden)

target_link_libraries(audiotap
        log
        dl
)