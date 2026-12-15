cmake_minimum_required(VERSION 3.22)
project(rymosh_pipeline CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(FFMPEG_DIR ${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg)
set(RIFE_SRC ${CMAKE_CURRENT_SOURCE_DIR}/cpp/rife)
set(NCNN_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/ncnn)

# ---------------------------------------------------------------- Vulkan (NDK)
find_path(Vulkan_INCLUDE_DIR vulkan/vulkan.h
    PATHS ${CMAKE_SYSROOT}/usr/include NO_DEFAULT_PATH)
set(_vulkan_base ${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android)
if(DEFINED ANDROID_PLATFORM_LEVEL AND EXISTS ${_vulkan_base}/${ANDROID_PLATFORM_LEVEL}/libvulkan.so)
    set(Vulkan_LIBRARY ${_vulkan_base}/${ANDROID_PLATFORM_LEVEL}/libvulkan.so CACHE FILEPATH "" FORCE)
else()
    set(Vulkan_LIBRARY ${_vulkan_base}/libvulkan.so CACHE FILEPATH "" FORCE)
endif()
find_package(Vulkan REQUIRED)

# ------------------------------------------------------------------------- ncnn
include(${CMAKE_CURRENT_SOURCE_DIR}/ncnn-options.cmake)

add_subdirectory(${NCNN_DIR} ${CMAKE_BINARY_DIR}/ncnn)

# ------------------------------------------------------------------ shader headers
set(SHADER_OUT ${CMAKE_BINARY_DIR}/shaders)
file(GLOB RIFE_SHADERS ${RIFE_SRC}/*.comp)
add_custom_command(
    OUTPUT ${SHADER_OUT}/.stamp
    COMMAND ${CMAKE_COMMAND} -E make_directory ${SHADER_OUT}
    COMMAND python3 ${CMAKE_CURRENT_SOURCE_DIR}/../scripts/gen_shader_headers.py ${RIFE_SRC} ${SHADER_OUT}
    COMMAND ${CMAKE_COMMAND} -E touch ${SHADER_OUT}/.stamp
    DEPENDS ${RIFE_SHADERS} ${CMAKE_CURRENT_SOURCE_DIR}/../scripts/gen_shader_headers.py
    COMMENT "Generating RIFE shader headers"
    VERBATIM)
add_custom_target(rife_shaders DEPENDS ${SHADER_OUT}/.stamp)

# --------------------------------------------------------------------- pipeline
set(FFMPEG_LIBS
    ${FFMPEG_DIR}/libavformat.so
    ${FFMPEG_DIR}/libavcodec.so
    ${FFMPEG_DIR}/libavutil.so
    ${FFMPEG_DIR}/libswscale.so
    ${FFMPEG_DIR}/libswresample.so
    ${FFMPEG_DIR}/libavfilter.so
    ${FFMPEG_DIR}/libavdevice.so)

add_library(rife_pipeline SHARED
    cpp/pipeline.cpp
    cpp/rife/rife.cpp
    cpp/rife/warp.cpp)

add_dependencies(rife_pipeline rife_shaders)

target_include_directories(rife_pipeline PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/cpp
    ${RIFE_SRC}
    ${SHADER_OUT}
    ${FFMPEG_DIR}/include)

target_compile_options(rife_pipeline PRIVATE -O3)

target_link_options(rife_pipeline PRIVATE -Wl,-z,max-page-size=16384 -Wl,-s)

target_link_libraries(rife_pipeline PRIVATE
    ncnn
    Vulkan::Vulkan
    android
    log
    ${FFMPEG_LIBS})
