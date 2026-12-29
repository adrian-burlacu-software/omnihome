cmake_minimum_required(VERSION 3.22)
project(omnihome_display_test C)
add_library(omnihome_display_test SHARED display_test.c)
target_link_libraries(omnihome_display_test android nativewindow log)
