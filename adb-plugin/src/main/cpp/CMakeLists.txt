cmake_minimum_required(VERSION 3.31.0)

project("saltfish_adb_pairing")

find_package(boringssl REQUIRED CONFIG)

# Reuse the exact Stellar/Shizuku-compatible pairing JNI implementation from
# the main app so AdbPairingClient can load libadb.so inside the plugin process.
add_library(adb SHARED ../../../../app/src/main/cpp/adb_pairing.cpp)

target_include_directories(adb PRIVATE ../../../../app/src/main/cpp)

find_library(log-lib log)
target_link_libraries(adb ${log-lib} boringssl::crypto_static)
