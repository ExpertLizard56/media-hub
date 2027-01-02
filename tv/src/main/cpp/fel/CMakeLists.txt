# Dolby Vision profile 7 FEL on the 2026 Onn 4K Pro (jarvis2): libfeljni.so (the JNI glue, fel_jni.cpp,
# from Felo's silofel.cpp with its names changed) and libdvfelplay.so (dvfelplay/, copied unchanged from
# github.com/signde/silo-android native/firetv-fel at v0.3.0, GPL-2.0-or-later). Built by build.sh, not by
# the app's own build; its output is committed in src/main/jniLibs/armeabi-v7a.
# No kernel module is bundled (DVFEL_KO unset): on jarvis2, kushmint's Magisk module loads it and makes
# /dev/dvfel, and dvfp_available() only checks for it.
cmake_minimum_required(VERSION 3.18)
project(tv_fel C CXX)
set(DVFP_BUILD_TEST OFF CACHE BOOL "" FORCE)
add_subdirectory(dvfelplay)
add_library(feljni SHARED fel_jni.cpp)
target_compile_features(feljni PRIVATE cxx_std_17)
target_link_libraries(feljni PRIVATE dvfelplay log)
target_link_options(feljni PRIVATE -Wl,-z,max-page-size=16384)
install(TARGETS feljni dvfelplay LIBRARY DESTINATION .)
