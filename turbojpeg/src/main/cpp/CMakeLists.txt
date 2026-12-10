cmake_minimum_required(VERSION 3.22.1)
project(dashline_turbojpeg C)

# libjpeg-turbo refuses add_subdirectory(); its docs ask downstream builds to use ExternalProject.
# Built with the same NDK toolchain/ABI, static, with NEON SIMD required. The release is pinned by hash.
include(ExternalProject)
ExternalProject_Add(libjpeg_turbo
    URL https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.1.0/libjpeg-turbo-3.1.0.tar.gz
    URL_HASH SHA256=9564c72b1dfd1d6fe6274c5f95a8d989b59854575d4bbee44ade7bc17aa9bc93
    CMAKE_GENERATOR ${CMAKE_GENERATOR}
    CMAKE_ARGS
        -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
        -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM}
        -DCMAKE_BUILD_TYPE=Release
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DCMAKE_INSTALL_PREFIX=<INSTALL_DIR>
        -DCMAKE_INSTALL_LIBDIR=lib
        -DENABLE_SHARED=OFF
        -DENABLE_STATIC=ON
        -DWITH_TURBOJPEG=ON
        -DREQUIRE_SIMD=ON
    BUILD_BYPRODUCTS <INSTALL_DIR>/lib/libturbojpeg.a
)
ExternalProject_Get_Property(libjpeg_turbo INSTALL_DIR)
file(MAKE_DIRECTORY ${INSTALL_DIR}/include)

add_library(turbojpeg_static STATIC IMPORTED)
set_target_properties(turbojpeg_static PROPERTIES IMPORTED_LOCATION ${INSTALL_DIR}/lib/libturbojpeg.a)
add_dependencies(turbojpeg_static libjpeg_turbo)

add_library(dashline_turbojpeg SHARED turbojpeg_jni.c)
target_include_directories(dashline_turbojpeg PRIVATE ${INSTALL_DIR}/include)
target_link_libraries(dashline_turbojpeg turbojpeg_static)
# Export only the JNI entry points and drop whatever of libjpeg-turbo the bridge never calls.
target_link_options(dashline_turbojpeg PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
