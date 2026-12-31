cmake_minimum_required(VERSION 3.22.1)
project(pxai C)

add_library(pxai SHARED pxai.c)
target_compile_options(pxai PRIVATE -O3 -ffast-math)
target_link_libraries(pxai m)
