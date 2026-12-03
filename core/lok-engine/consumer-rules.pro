# Keep JNI callbacks invoked from liblok_bridge.so
-keep class com.libreproject.core.lok.NativeLokBridge {
    native <methods>;
    void onNativeCallback(java.lang.String, int, int, java.lang.String);
}
