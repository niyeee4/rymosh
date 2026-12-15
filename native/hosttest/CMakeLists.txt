cmake_minimum_required(VERSION 3.22)
project(rife_hosttest CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

find_package(PkgConfig REQUIRED)
find_package(Vulkan REQUIRED)
find_package(Threads REQUIRED)
find_package(OpenMP)

set(NCNN_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/ncnn)
include(${CMAKE_CURRENT_SOURCE_DIR}/../ncnn-options.cmake)
add_subdirectory(${NCNN_DIR} ${CMAKE_BINARY_DIR}/ncnn)

set(RIFE_SRC ${CMAKE_CURRENT_SOURCE_DIR}/../cpp/rife)
set(SHADER_OUT ${CMAKE_BINARY_DIR}/shaders)
file(GLOB RIFE_SHADERS ${RIFE_SRC}/*.comp)
add_custom_command(
    OUTPUT ${SHADER_OUT}/.stamp
    COMMAND ${CMAKE_COMMAND} -E make_directory ${SHADER_OUT}
    COMMAND python3 ${CMAKE_CURRENT_SOURCE_DIR}/../../scripts/gen_shader_headers.py ${RIFE_SRC} ${SHADER_OUT}
    COMMAND ${CMAKE_COMMAND} -E touch ${SHADER_OUT}/.stamp
    DEPENDS ${RIFE_SHADERS}
    VERBATIM)
add_custom_target(rife_shaders DEPENDS ${SHADER_OUT}/.stamp)

pkg_check_modules(FFMPEG REQUIRED IMPORTED_TARGET
    libavformat libavcodec libavutil libswscale libswresample libavfilter libavdevice)

add_executable(rife_hosttest
    main.cpp
    ../cpp/pipeline.cpp
    ../cpp/rife/rife.cpp
    ../cpp/rife/warp.cpp)
add_dependencies(rife_hosttest rife_shaders)
target_include_directories(rife_hosttest PRIVATE
    ../cpp
    ${RIFE_SRC}
    ${SHADER_OUT})
target_compile_options(rife_hosttest PRIVATE -g -O1)
target_link_libraries(rife_hosttest PRIVATE
    ncnn
    Vulkan::Vulkan
    PkgConfig::FFMPEG
    Threads::Threads)
if(OPENMP_FOUND)
    target_compile_options(rife_hosttest PRIVATE -g -O1)
target_link_libraries(rife_hosttest PRIVATE OpenMP::OpenMP_CXX)
endif()
