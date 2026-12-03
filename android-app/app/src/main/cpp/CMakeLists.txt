cmake_minimum_required(VERSION 3.31)
project(llama_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options(-O3)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod+i8mm" CACHE STRING "" FORCE)
set(GGML_OPENCL ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(opencl_headers
    URL https://github.com/KhronosGroup/OpenCL-Headers/archive/82f60316cc142e7b21dc1d8983b26de18858fbd9.tar.gz
    URL_HASH SHA256=7576bc8ba67af73ef30ae28096b4d19b953e7767960f24fba0e14d97e732f62d)
FetchContent_Declare(opencl_loader
    URL https://github.com/KhronosGroup/OpenCL-ICD-Loader/archive/007c8e892f52e9b9f288830cbce30ab2f97760d0.tar.gz
    URL_HASH SHA256=75ddc4e05057b3e6b6e3f0a074b288c15d03ba8daa0cfa39db4256724358353b)
set(OPENCL_HEADERS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPENCL_HEADERS_BUILD_CXX_TESTS OFF CACHE BOOL "" FORCE)
set(ENABLE_OPENCL_LAYERS OFF CACHE BOOL "" FORCE)
# Link-time stub only: a statically linked ICD loader exports cl* symbols that clash with the
# vendor driver and deadlock in clGetPlatformIDs. The APK excludes it so the vendor library loads.
set(OPENCL_ICD_LOADER_BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(opencl_headers opencl_loader)
set(OpenCL_INCLUDE_DIR "${opencl_headers_SOURCE_DIR}" CACHE PATH "" FORCE)
set(OpenCL_LIBRARY OpenCL CACHE STRING "" FORCE)

add_subdirectory(llama.cpp)
# Kernel sources contain UTF-8 comments even on Windows hosts using a different code page.
set_property(DIRECTORY llama.cpp/ggml/src/ggml-opencl PROPERTY RULE_LAUNCH_CUSTOM
    "\"${CMAKE_COMMAND}\" -E env PYTHONUTF8=1")
add_library(llama_jni SHARED llama_jni.cpp)
target_link_libraries(llama_jni PRIVATE llama llama-common android log)
