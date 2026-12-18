cmake_minimum_required(VERSION 3.22)
project(otterllama CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Rutas inyectadas desde la línea de comandos:
#   LLAMA_SRC = raíz de llama.cpp (headers)
#   LLAMA_BIN = directorio con los .so compilados (build-arm64-vulkan/bin)
if(NOT DEFINED LLAMA_SRC)
    set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../llama.cpp")
endif()
if(NOT DEFINED LLAMA_BIN)
    set(LLAMA_BIN "${CMAKE_CURRENT_LIST_DIR}/../build-arm64-vulkan/bin")
endif()

add_library(otterllama SHARED otter_llama.cpp)

target_include_directories(otterllama PRIVATE
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src
        ${LLAMA_SRC}/src)

# Librerías ya compiladas para Android arm64.
foreach(lib_name llama llama-common ggml ggml-base)
    add_library(${lib_name} SHARED IMPORTED)
    set_target_properties(${lib_name} PROPERTIES
            IMPORTED_LOCATION "${LLAMA_BIN}/lib${lib_name}.so")
endforeach()

target_link_libraries(otterllama
        llama
        llama-common
        ggml
        ggml-base
        android
        log)
