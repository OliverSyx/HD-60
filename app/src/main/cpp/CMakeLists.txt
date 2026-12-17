cmake_minimum_required(VERSION 3.22.1)
project(hd60 C CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(TP ${CMAKE_CURRENT_SOURCE_DIR}/third_party)
if(NOT EXISTS ${TP}/ncnn/${ANDROID_ABI}/lib/cmake/ncnn/ncnnConfig.cmake)
    message(FATAL_ERROR "Dependensi belum diunduh. Jalankan: scripts/fetch_deps.sh")
endif()

# ncnn prebuilt dibuat tanpa RTTI/exception -> samakan agar tidak ada undefined typeinfo
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -fno-rtti -fno-exceptions -O3")

set(ncnn_DIR ${TP}/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

include_directories(${CMAKE_CURRENT_BINARY_DIR})

# ---------------------------------------------------------------- RIFE
# Shader RIFE dikompilasi saat runtime oleh ncnn (online SPIR-V),
# jadi cukup diubah menjadi header heksadesimal lewat script CMake.
set(RIFE_DIR ${TP}/rife)
file(GLOB RIFE_COMPS RELATIVE ${RIFE_DIR} ${RIFE_DIR}/*.comp)
set(SHADER_HEADERS "")
foreach(comp ${RIFE_COMPS})
    get_filename_component(name ${comp} NAME_WE)
    set(out ${CMAKE_CURRENT_BINARY_DIR}/${name}.comp.hex.h)
    add_custom_command(
        OUTPUT ${out}
        COMMAND ${CMAKE_COMMAND}
                -DSHADER_SRC=${RIFE_DIR}/${comp}
                -DSHADER_COMP_HEADER=${out}
                -P ${RIFE_DIR}/generate_shader_comp_header.cmake
        DEPENDS ${RIFE_DIR}/${comp}
        VERBATIM)
    list(APPEND SHADER_HEADERS ${out})
endforeach()

# ---------------------------------------------------------- Real-ESRGAN
# Shader Real-ESRGAN dikompilasi saat build memakai glslangValidator (host).
set(ESR_DIR ${TP}/realesrgan)
find_program(GLSLANG_VALIDATOR NAMES glslangValidator NO_CMAKE_FIND_ROOT_PATH)
if(NOT GLSLANG_VALIDATOR)
    message(FATAL_ERROR "glslangValidator tidak ditemukan. Instal: sudo apt-get install glslang-tools")
endif()

macro(esr_shader comp variant defs)
    get_filename_component(name ${comp} NAME_WE)
    set(out ${CMAKE_CURRENT_BINARY_DIR}/${name}${variant}.spv.hex.h)
    add_custom_command(
        OUTPUT ${out}
        COMMAND ${GLSLANG_VALIDATOR} ${defs} -V -s -x -o ${out} ${ESR_DIR}/${comp}
        DEPENDS ${ESR_DIR}/${comp}
        VERBATIM)
    list(APPEND SHADER_HEADERS ${out})
endmacro()

foreach(comp realesrgan_preproc.comp realesrgan_postproc.comp
             realesrgan_preproc_tta.comp realesrgan_postproc_tta.comp)
    esr_shader(${comp} "" "")
    esr_shader(${comp} "_fp16s" "-DNCNN_fp16_storage=1")
    esr_shader(${comp} "_int8s" "-DNCNN_fp16_storage=1;-DNCNN_int8_storage=1")
endforeach()

add_custom_target(hd60_shaders DEPENDS ${SHADER_HEADERS})

# ------------------------------------------------------------- library
add_library(hd60 SHARED
    hd60_jni.cpp
    ${RIFE_DIR}/rife.cpp
    ${RIFE_DIR}/warp.cpp
    ${ESR_DIR}/realesrgan.cpp)
add_dependencies(hd60 hd60_shaders)
target_include_directories(hd60 PRIVATE ${RIFE_DIR} ${ESR_DIR})
target_link_libraries(hd60 ncnn android jnigraphics log)
