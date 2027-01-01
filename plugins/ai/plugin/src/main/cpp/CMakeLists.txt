cmake_minimum_required(VERSION 3.22.1)
project(qwen C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# One library with llama.cpp linked into it, CPU only.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(off LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER
        LLAMA_BUILD_APP LLAMA_OPENSSL GGML_OPENMP GGML_NATIVE GGML_LLAMAFILE)
    set(${off} OFF CACHE BOOL "" FORCE)
endforeach()
if(ANDROID)
    # Dot product and half floats make the model several times faster. Engine refuses older processors.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

include(FetchContent)
FetchContent_Declare(llama URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/b13869.tar.gz)
FetchContent_MakeAvailable(llama)

add_library(qwen SHARED qwen.cpp)
target_compile_options(qwen PRIVATE -O3)
target_link_libraries(qwen PRIVATE llama)
if(NOT ANDROID)    # the check on a desktop
    find_package(JNI REQUIRED)
    target_include_directories(qwen PRIVATE ${JNI_INCLUDE_DIRS})
endif()
