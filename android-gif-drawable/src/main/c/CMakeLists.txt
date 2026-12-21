cmake_minimum_required(VERSION 3.22...4.4.5)
project(androidGifDrawable)

set(CMAKE_VERBOSE_MAKEFILE on)
set(can_use_assembler TRUE)
enable_language(ASM)

set(SOURCES)

file(GLOB_RECURSE SOURCES "*.c")

if((${ANDROID_ABI} STREQUAL "armeabi") OR (${ANDROID_ABI} STREQUAL "armeabi-v7a"))
    list(APPEND SOURCES	memset.arm.S)
endif((${ANDROID_ABI} STREQUAL "armeabi") OR (${ANDROID_ABI} STREQUAL "armeabi-v7a"))

add_library(pl_droidsonroids_gif SHARED ${SOURCES})

set(LIBS)
list(APPEND LIBS
	jnigraphics
    android
    GLESv2
    log
)

target_link_libraries(pl_droidsonroids_gif ${LIBS})
target_link_options(pl_droidsonroids_gif PRIVATE "-Wl,-z,max-page-size=16384")
