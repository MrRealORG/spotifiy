cmake_minimum_required(VERSION 3.22.1)
project("aimcore")

add_library(aimcore SHARED
        aim_core.cpp)

find_library(log-lib log)

target_compile_options(aimcore PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_libraries(aimcore ${log-lib})
