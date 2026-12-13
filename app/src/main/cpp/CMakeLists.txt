cmake_minimum_required(VERSION 3.22.1)
project(node_bridge)

# libnode.so 由 Gradle fetchNodeRuntime 任务下载校验后放到
# build/generated/node-jniLibs/<abi>/，构建时链接、打包时随 jniLibs 进 APK。
add_library(node SHARED IMPORTED)
set_target_properties(node PROPERTIES
    IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/../../../build/generated/node-jniLibs/${ANDROID_ABI}/libnode.so)

add_library(node_bridge SHARED node_bridge.cpp)
target_link_libraries(node_bridge node log)
# 16KB 页对齐（Android 15+/真机 Android 17）
target_link_options(node_bridge PRIVATE "-Wl,-z,max-page-size=16384")
