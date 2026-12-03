LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

LOCAL_MODULE := lok_bridge
LOCAL_SRC_FILES := \
    embedded_rasterizer.cpp \
    lok_bridge_jni.cpp

LOCAL_CPPFLAGS := -std=c++20 -fvisibility=hidden -O2 -Wall -Wextra -Wno-unused-parameter
# Android 15+ mandatory 16KB ELF page alignment (ARCHITECTURE.md Section 7.5)
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
LOCAL_LDLIBS := -landroid -llog -ldl

include $(BUILD_SHARED_LIBRARY)
