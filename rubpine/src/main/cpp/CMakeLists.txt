cmake_minimum_required(VERSION 3.22.1)
project(RubPine LANGUAGES C CXX ASM)

# One native compiler/linker at a time even when CMake/Ninja is invoked by AGP.
set_property(GLOBAL PROPERTY JOB_POOLS rubpine_compile=1 rubpine_link=1)
set(CMAKE_JOB_POOL_COMPILE rubpine_compile)
set(CMAKE_JOB_POOL_LINK rubpine_link)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(C_FLAGS "-Wall -Wextra -fvisibility=hidden -fvisibility-inlines-hidden -fno-exceptions -fno-rtti -flto=thin")
set(LINKER_FLAGS "-fuse-ld=lld -flto=thin -Wl,--thinlto-jobs=1 -Wl,--hash-style=both -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")
if (CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(C_FLAGS "${C_FLAGS} -ffixed-x18")
endif()

set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${C_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${C_FLAGS}")

set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} ${LINKER_FLAGS}")
set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} ${LINKER_FLAGS}")
set(CMAKE_EXE_LINKER_FLAGS "${CMAKE_EXE_LINKER_FLAGS} ${LINKER_FLAGS}")

include_directories(external/xz-embedded/linux/include/linux external/xz-embedded/userspace)

set(XZ_EMBEDDED_SOURCE
        external/xz-embedded/linux/lib/xz/xz_crc32.c
        external/xz-embedded/linux/lib/xz/xz_dec_lzma2.c
        external/xz-embedded/linux/lib/xz/xz_dec_stream.c)

set(PINE_SOURCES
        pine.cpp
        ruler.cpp
        android.cpp
        jni_bridge.cpp
        art/art_method.cpp
        art/thread.cpp
        art/jit.cpp
        trampoline/trampoline_installer.cpp
        utils/memory.cpp
        utils/scoped_memory_access_protection.cpp
        utils/elf_image.cpp
        utils/well_known_classes.cpp
        ${XZ_EMBEDDED_SOURCE})

if (CMAKE_ANDROID_ARCH_ABI STREQUAL "armeabi-v7a")
    set(PINE_SOURCES
            ${PINE_SOURCES}
            trampoline/arch/thumb2.cpp
            trampoline/arch/thumb2.S)
elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(PINE_SOURCES
            ${PINE_SOURCES}
            trampoline/arch/arm64.cpp
            trampoline/arch/arm64.S)
elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "x86")
    set(PINE_SOURCES
            ${PINE_SOURCES}
            trampoline/arch/x86.cpp)
else()
    message(FATAL_ERROR "Unsupported cpu abi ${CMAKE_ANDROID_ARCH_ABI} (Only armeabi-v7a and arm64-v8a are now supported)!")
endif()

add_library(rubpine SHARED ${PINE_SOURCES})

find_library(log-lib log)
# Use the pinned NDK's static libc++; no unaligned third-party C++ runtime AAR.
target_link_libraries(rubpine ${log-lib})
