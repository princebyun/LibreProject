LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

LOCAL_MODULE := lok_bridge
LOCAL_SRC_FILES := \
    lok_bridge_jni.cpp

LOCAL_CPPFLAGS := -std=c++20 -fvisibility=hidden -O2 -Wall -Wextra -Wno-unused-parameter
# Android 15+ mandatory 16KB ELF page alignment (ARCHITECTURE.md Section 7.5)
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--no-undefined
LOCAL_LDLIBS := -landroid -ljnigraphics -llog -ldl

include $(BUILD_SHARED_LIBRARY)
