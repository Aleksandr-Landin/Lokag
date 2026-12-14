cmake_minimum_required(VERSION 3.22.1)
project("lokagllm")

# Подключаем исходники llama.cpp
set(LLAMA_DIR ${CMAKE_SOURCE_DIR}/llama.cpp)
add_subdirectory(${LLAMA_DIR} ${CMAKE_BINARY_DIR}/llama.cpp)

# Наша библиотека-мост
add_library(${CMAKE_PROJECT_NAME} SHARED native-lib.cpp)

target_link_libraries(${CMAKE_PROJECT_NAME}
    llama
    android
    log
)

# Если включен Vulkan, линкуем его
if(GGML_VULKAN)
    find_package(Vulkan REQUIRED)
    target_link_libraries(${CMAKE_PROJECT_NAME} Vulkan::Vulkan)
endif()
