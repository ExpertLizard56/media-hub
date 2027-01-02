# The MPEG-2 video decoder for devices without one (Oct 3): antenna channels are
# MPEG-2, which the Onn boxes decode in hardware but his Samsung phone can't, so it played their
# sound over a black picture. libmpeg2/ is Android's own software decoder (Ittiam, Apache 2.0),
# copied unchanged from android.googlesource.com/platform/external/libmpeg2 at a97c2a1f (v1.3.0);
# the source lists and flags below follow its Android.bp, per processor.
cmake_minimum_required(VERSION 3.22.1)
project(tv_mpeg2 C CXX ASM)

set(M2 ${CMAKE_CURRENT_SOURCE_DIR}/libmpeg2)

set(SOURCES
    ${M2}/common/icv_sad.c
    ${M2}/common/icv_variance.c
    ${M2}/common/ideint.c
    ${M2}/common/ideint_cac.c
    ${M2}/common/ideint_debug.c
    ${M2}/common/ideint_function_selector_generic.c
    ${M2}/common/ideint_utils.c
    ${M2}/common/impeg2_buf_mgr.c
    ${M2}/common/impeg2_disp_mgr.c
    ${M2}/common/impeg2_format_conv.c
    ${M2}/common/impeg2_globals.c
    ${M2}/common/impeg2_idct.c
    ${M2}/common/impeg2_inter_pred.c
    ${M2}/common/impeg2_job_queue.c
    ${M2}/common/impeg2_mem_func.c
    ${M2}/common/ithread.c
    ${M2}/decoder/impeg2d_api_main.c
    ${M2}/decoder/impeg2d_bitstream.c
    ${M2}/decoder/impeg2d_debug.c
    ${M2}/decoder/impeg2d_dec_hdr.c
    ${M2}/decoder/impeg2d_decoder.c
    ${M2}/decoder/impeg2d_d_pic.c
    ${M2}/decoder/impeg2d_function_selector_generic.c
    ${M2}/decoder/impeg2d_globals.c
    ${M2}/decoder/impeg2d_i_pic.c
    ${M2}/decoder/impeg2d_mc.c
    ${M2}/decoder/impeg2d_mv_dec.c
    ${M2}/decoder/impeg2d_pic_proc.c
    ${M2}/decoder/impeg2d_pnb_pic.c
    ${M2}/decoder/impeg2d_vld.c
    ${M2}/decoder/impeg2d_vld_tables.c
    ${M2}/decoder/impeg2d_deinterlace.c)

set(DEFINES _LIB MULTICORE ANDROID)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # A phone: the NEON-optimised routines.
    list(APPEND SOURCES
        ${M2}/common/arm/ideint_function_selector.c
        ${M2}/common/arm/ideint_function_selector_av8.c
        ${M2}/common/armv8/icv_sad_av8.s
        ${M2}/common/armv8/icv_variance_av8.s
        ${M2}/common/armv8/ideint_cac_av8.s
        ${M2}/common/armv8/ideint_spatial_filter_av8.s
        ${M2}/common/armv8/impeg2_format_conv.s
        ${M2}/common/armv8/impeg2_idct.s
        ${M2}/common/armv8/impeg2_inter_pred.s
        ${M2}/common/armv8/impeg2_mem_func.s
        ${M2}/common/armv8/impeg2_neon_macros.s
        ${M2}/decoder/arm/impeg2d_function_selector.c
        ${M2}/decoder/arm/impeg2d_function_selector_av8.c)
    list(APPEND DEFINES ARMV8 ARM DEFAULT_ARCH=D_ARCH_ARMV8_GENERIC)
    set(ARCH_INCLUDES ${M2}/common/armv8 ${M2}/decoder/arm)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    # 32-bit phones and tablets (and the Onn boxes' 32-bit apps, which decode MPEG-2 in hardware
    # and never use this): the NEON routines, which every armeabi-v7a device Android 8+ runs on has.
    list(APPEND SOURCES
        ${M2}/common/arm/ideint_function_selector.c
        ${M2}/decoder/arm/impeg2d_function_selector.c
        ${M2}/common/arm/icv_sad_a9.s
        ${M2}/common/arm/icv_variance_a9.s
        ${M2}/common/arm/ideint_cac_a9.s
        ${M2}/common/arm/ideint_function_selector_a9.c
        ${M2}/common/arm/ideint_spatial_filter_a9.s
        ${M2}/common/arm/impeg2_format_conv.s
        ${M2}/common/arm/impeg2_idct.s
        ${M2}/common/arm/impeg2_inter_pred.s
        ${M2}/common/arm/impeg2_mem_func.s
        ${M2}/decoder/arm/impeg2d_function_selector_a9q.c)
    list(APPEND DEFINES ARM DEFAULT_ARCH=D_ARCH_ARM_A9Q)
    set(ARCH_INCLUDES ${M2}/common/arm ${M2}/decoder/arm)
    set(ARCH_FLAGS -marm -mfpu=neon)
elseif(ANDROID_ABI STREQUAL "x86_64")
    # The emulator the phone build is tested on.
    list(APPEND SOURCES
        ${M2}/decoder/x86/impeg2d_function_selector.c
        ${M2}/decoder/x86/impeg2d_function_selector_ssse3.c
        ${M2}/decoder/x86/impeg2d_function_selector_sse42.c
        ${M2}/common/x86/ideint_function_selector.c
        ${M2}/common/x86/ideint_function_selector_ssse3.c
        ${M2}/common/x86/ideint_function_selector_sse42.c
        ${M2}/common/x86/icv_variance_ssse3.c
        ${M2}/common/x86/icv_sad_ssse3.c
        ${M2}/common/x86/ideint_cac_ssse3.c
        ${M2}/common/x86/ideint_spatial_filter_ssse3.c
        ${M2}/common/x86/impeg2_idct_recon_sse42_intr.c
        ${M2}/common/x86/impeg2_inter_pred_sse42_intr.c
        ${M2}/common/x86/impeg2_mem_func_sse42_intr.c)
    list(APPEND DEFINES X86 DISABLE_AVX2 DEFAULT_ARCH=D_ARCH_X86_SSE42)
    set(ARCH_INCLUDES ${M2}/common/x86 ${M2}/decoder/x86)
    set(ARCH_FLAGS -msse4.2 -mno-avx)
else()
    message(FATAL_ERROR "No MPEG-2 decoder build for ${ANDROID_ABI}")
endif()

add_library(mpeg2dec STATIC ${SOURCES})
target_include_directories(mpeg2dec PUBLIC ${M2}/common ${M2}/decoder ${ARCH_INCLUDES})
# log/log.h: a stand-in for the platform header (shim/log/log.h).
target_include_directories(mpeg2dec PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/shim)
target_compile_definitions(mpeg2dec PRIVATE ${DEFINES})
# Kept small: only the JNI functions are exported, and code nothing calls is left out.
target_compile_options(mpeg2dec PRIVATE -O3 -fPIC -UKEEP_THREADS_ACTIVE -fvisibility=hidden
    -ffunction-sections -fdata-sections ${ARCH_FLAGS} $<$<COMPILE_LANGUAGE:C>:-w>)

add_library(tv_mpeg2 SHARED mpeg2_jni.cc)
target_link_libraries(tv_mpeg2 mpeg2dec android)
target_compile_options(tv_mpeg2 PRIVATE -O2 -Wall -fvisibility=hidden -ffunction-sections -fdata-sections)
# 16 KB pages (newer Android devices) as well as 4 KB; unused sections dropped.
target_link_options(tv_mpeg2 PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
