cmake_minimum_required(VERSION 3.22.1)
project("lokagllm")

set(LLAMA_DIR ${CMAKE_SOURCE_DIR}/llama.cpp)
add_subdirectory(${LLAMA_DIR} ${CMAKE_BINARY_DIR}/llama.cpp)

add_library(${CMAKE_PROJECT_NAME} SHARED native-lib.cpp)

target_link_libraries(${CMAKE_PROJECT_NAME}
    llama
    android
    log
    OpenMP::OpenMP_CXX
)
