#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "embedded_rasterizer.h"
#include "lok_abi.h"

#define LOG_TAG "LokBridgeJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* gJvm = nullptr;
jobject gBridgeGlobalRef = nullptr;
jmethodID gOnNativeCallbackMethod = nullptr;

std::mutex gRuntimeMutex;
void* gLoDlHandle = nullptr;
LibreOfficeKit* gLokOffice = nullptr;
bool gUsingFullLok = false;
std::atomic<int64_t> gNextDocHandle{1};

struct NativeSessionHolder {
    std::string sessionId;
    int32_t primaryViewId = 0;
    LibreOfficeKitDocument* lokDoc = nullptr;
    libre::EmbeddedDocumentModel embeddedModel;
};

std::unordered_map<int64_t, std::unique_ptr<NativeSessionHolder>> gSessions;

std::string jstringToStdString(JNIEnv* env, jstring input) {
    if (!input) return "";
    const char* chars = env->GetStringUTFChars(input, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(input, chars);
    return result;
}

void emitCallbackToKotlin(
    const std::string& sessionId,
    int32_t viewId,
    int32_t callbackType,
    const char* payload) {
    if (!gJvm || !gBridgeGlobalRef || !gOnNativeCallbackMethod) return;

    JNIEnv* env = nullptr;
    bool attached = false;
    jint status = gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (gJvm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return;
        }
        attached = true;
    } else if (status != JNI_OK) {
        return;
    }

    jstring jSession = env->NewStringUTF(sessionId.c_str());
    jstring jPayload = env->NewStringUTF(payload ? payload : "");
    env->CallVoidMethod(
        gBridgeGlobalRef,
        gOnNativeCallbackMethod,
        jSession,
        static_cast<jint>(viewId),
        static_cast<jint>(callbackType),
        jPayload);
    env->DeleteLocalRef(jSession);
    env->DeleteLocalRef(jPayload);

    if (attached) {
        gJvm->DetachCurrentThread();
    }
}

void lokDocumentCallbackTrampoline(int nType, const char* pPayload, void* pData) {
    auto* holder = static_cast<NativeSessionHolder*>(pData);
    if (!holder) return;
    emitCallbackToKotlin(holder->sessionId, holder->primaryViewId, nType, pPayload);
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeInitialize(
    JNIEnv* env,
    jobject thiz,
    jstring jNativeLibDir,
    jstring jUserProfileDir) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);

    if (!gBridgeGlobalRef) {
        gBridgeGlobalRef = env->NewGlobalRef(thiz);
        jclass cls = env->GetObjectClass(thiz);
        gOnNativeCallbackMethod = env->GetMethodID(
            cls,
            "onNativeCallback",
            "(Ljava/lang/String;IILjava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }

    if (gLokOffice != nullptr) {
        return 0;  // FULL_LIBREOFFICE_KIT
    }

    const std::string libDir = jstringToStdString(env, jNativeLibDir);
    const std::string profileDir = jstringToStdString(env, jUserProfileDir);
    const std::string candidatePath = libDir.empty()
        ? "liblo-native-code.so"
        : (libDir + "/liblo-native-code.so");

    gLoDlHandle = dlopen(candidatePath.c_str(), RTLD_LAZY);
    if (!gLoDlHandle) {
        gLoDlHandle = dlopen("liblo-native-code.so", RTLD_LAZY);
    }

    if (gLoDlHandle) {
        auto init2 = reinterpret_cast<LokInit2Fn>(dlsym(gLoDlHandle, "libreofficekit_hook_2"));
        if (init2) {
            gLokOffice = init2(libDir.c_str(), profileDir.c_str());
        } else {
            auto init1 = reinterpret_cast<LokInitFn>(dlsym(gLoDlHandle, "libreofficekit_hook"));
            if (init1) {
                gLokOffice = init1(libDir.c_str());
            }
        }
    }

    if (gLokOffice != nullptr) {
        gUsingFullLok = true;
        LOGI("Initialized full LibreOfficeKit runtime from %s", candidatePath.c_str());
        return 0;  // FULL_LIBREOFFICE_KIT
    }

    gUsingFullLok = false;
    LOGI("liblo-native-code.so not bundled; active runtime is Embedded C++20 AHardwareBuffer Rasterizer");
    return 1;  // EMBEDDED_PREVIEW_ENGINE
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeOpenDocument(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jSessionId,
    jstring jFilePath,
    jstring jTitle,
    jint jFamilyOrdinal,
    jlong jWidthTwips,
    jlong jHeightTwips,
    jobjectArray jPartNames,
    jobjectArray jPartLineBlocks) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);

    auto holder = std::make_unique<NativeSessionHolder>();
    holder->sessionId = jstringToStdString(env, jSessionId);
    holder->primaryViewId = 0;

    const std::string filePath = jstringToStdString(env, jFilePath);
    if (gUsingFullLok && gLokOffice && gLokOffice->pClass && gLokOffice->pClass->documentLoad) {
        holder->lokDoc = gLokOffice->pClass->documentLoad(gLokOffice, filePath.c_str());
        if (!holder->lokDoc) {
            LOGE("LOK documentLoad failed for %s", filePath.c_str());
            return -1L;
        }
        if (holder->lokDoc->pClass->initializeForRendering) {
            holder->lokDoc->pClass->initializeForRendering(holder->lokDoc, nullptr);
        }
        if (holder->lokDoc->pClass->registerCallback) {
            holder->lokDoc->pClass->registerCallback(
                holder->lokDoc,
                lokDocumentCallbackTrampoline,
                holder.get());
        }
    } else {
        holder->embeddedModel.title = jstringToStdString(env, jTitle);
        holder->embeddedModel.family = static_cast<libre::EmbeddedDocFamily>(jFamilyOrdinal);
        holder->embeddedModel.widthTwips = jWidthTwips;
        holder->embeddedModel.heightTwips = jHeightTwips;

        jsize partCount = jPartNames ? env->GetArrayLength(jPartNames) : 0;
        for (jsize i = 0; i < partCount; ++i) {
            libre::EmbeddedPartModel part;
            auto jName = static_cast<jstring>(env->GetObjectArrayElement(jPartNames, i));
            part.name = jstringToStdString(env, jName);
            env->DeleteLocalRef(jName);

            if (jPartLineBlocks && i < env->GetArrayLength(jPartLineBlocks)) {
                auto jBlock = static_cast<jstring>(env->GetObjectArrayElement(jPartLineBlocks, i));
                std::string block = jstringToStdString(env, jBlock);
                env->DeleteLocalRef(jBlock);

                size_t pos = 0;
                while (pos <= block.size()) {
                    size_t nl = block.find('\n', pos);
                    if (nl == std::string::npos) {
                        part.lines.push_back(block.substr(pos));
                        break;
                    }
                    part.lines.push_back(block.substr(pos, nl - pos));
                    pos = nl + 1;
                }
            }
            holder->embeddedModel.parts.push_back(std::move(part));
        }
    }

    int64_t handle = gNextDocHandle.fetch_add(1);
    gSessions.emplace(handle, std::move(holder));
    return static_cast<jlong>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePaintTileToHardwareBuffer(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex,
    jlong tilePosXTwips,
    jlong tilePosYTwips,
    jlong tileWidthTwips,
    jlong tileHeightTwips,
    jobject jHardwareBuffer) {
    if (!jHardwareBuffer) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return JNI_FALSE;
    NativeSessionHolder* holder = it->second.get();

    AHardwareBuffer* ahb = AHardwareBuffer_fromHardwareBuffer(env, jHardwareBuffer);
    if (!ahb) return JNI_FALSE;

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    if (desc.width == 0 || desc.height == 0) return JNI_FALSE;

    void* lockedPixels = nullptr;
    int lockRes = AHardwareBuffer_lock(
        ahb,
        AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN,
        -1,
        nullptr,
        &lockedPixels);
    if (lockRes != 0 || !lockedPixels) {
        LOGE("AHardwareBuffer_lock failed: %d", lockRes);
        return JNI_FALSE;
    }

    if (holder->lokDoc && holder->lokDoc->pClass) {
        if (holder->lokDoc->pClass->paintPartTile) {
            holder->lokDoc->pClass->paintPartTile(
                holder->lokDoc,
                static_cast<unsigned char*>(lockedPixels),
                static_cast<int>(partIndex),
                static_cast<int>(desc.width),
                static_cast<int>(desc.height),
                static_cast<int>(tilePosXTwips),
                static_cast<int>(tilePosYTwips),
                static_cast<int>(tileWidthTwips),
                static_cast<int>(tileHeightTwips));
        } else if (holder->lokDoc->pClass->paintTile) {
            if (holder->lokDoc->pClass->setPart) {
                holder->lokDoc->pClass->setPart(holder->lokDoc, static_cast<int>(partIndex));
            }
            holder->lokDoc->pClass->paintTile(
                holder->lokDoc,
                static_cast<unsigned char*>(lockedPixels),
                static_cast<int>(desc.width),
                static_cast<int>(desc.height),
                static_cast<int>(tilePosXTwips),
                static_cast<int>(tilePosYTwips),
                static_cast<int>(tileWidthTwips),
                static_cast<int>(tileHeightTwips));
        }
    } else {
        libre::EmbeddedTileRasterizer::renderTile(
            holder->embeddedModel,
            static_cast<int32_t>(partIndex),
            static_cast<uint32_t*>(lockedPixels),
            static_cast<int32_t>(desc.width),
            static_cast<int32_t>(desc.height),
            static_cast<int32_t>(desc.stride),
            static_cast<int64_t>(tilePosXTwips),
            static_cast<int64_t>(tilePosYTwips),
            static_cast<int64_t>(tileWidthTwips),
            static_cast<int64_t>(tileHeightTwips));
    }

    AHardwareBuffer_unlock(ahb, nullptr);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetPart(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->setPart) {
        holder->lokDoc->pClass->setPart(holder->lokDoc, static_cast<int>(partIndex));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostUnoCommand(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jCommand,
    jstring jArgsJson,
    jboolean notifyWhenFinished) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    std::string cmd = jstringToStdString(env, jCommand);
    std::string args = jstringToStdString(env, jArgsJson);
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->postUnoCommand) {
        holder->lokDoc->pClass->postUnoCommand(
            holder->lokDoc,
            cmd.c_str(),
            args.empty() ? nullptr : args.c_str(),
            notifyWhenFinished == JNI_TRUE);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostMouseEvent(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint xTwip,
    jint yTwip,
    jint count,
    jint buttons,
    jint modifier) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->postMouseEvent) {
        holder->lokDoc->pClass->postMouseEvent(
            holder->lokDoc, type, xTwip, yTwip, count, buttons, modifier);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostKeyEvent(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint charCode,
    jint keyCode) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->postKeyEvent) {
        holder->lokDoc->pClass->postKeyEvent(holder->lokDoc, type, charCode, keyCode);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostExtTextInput(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint phase,
    jstring jText) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    std::string text = jstringToStdString(env, jText);
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->postWindowExtTextInputEvent) {
        holder->lokDoc->pClass->postWindowExtTextInputEvent(
            holder->lokDoc,
            0U,
            phase == 0 ? LOK_EXT_TEXTINPUT : LOK_EXT_TEXTINPUT_END,
            text.c_str());
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSendDialogEvent(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong windowId,
    jstring jArgsJson) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    std::string args = jstringToStdString(env, jArgsJson);
    if (gLokOffice && gLokOffice->pClass && gLokOffice->pClass->sendDialogEvent) {
        gLokOffice->pClass->sendDialogEvent(
            gLokOffice,
            static_cast<unsigned long long>(windowId),
            args.c_str());
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSaveAs(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jTargetPath,
    jstring jFormatFilter) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return JNI_FALSE;
    NativeSessionHolder* holder = it->second.get();
    std::string target = jstringToStdString(env, jTargetPath);
    std::string fmt = jstringToStdString(env, jFormatFilter);
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->saveAs) {
        int ok = holder->lokDoc->pClass->saveAs(
            holder->lokDoc,
            target.c_str(),
            fmt.empty() ? nullptr : fmt.c_str(),
            nullptr);
        return ok != 0 ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeTrimMemory(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint level) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    if (gLokOffice && gLokOffice->pClass && gLokOffice->pClass->trimMemory) {
        gLokOffice->pClass->trimMemory(gLokOffice, static_cast<int>(level));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeCloseDocument(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->destroy) {
        holder->lokDoc->pClass->destroy(holder->lokDoc);
    }
    gSessions.erase(it);
}
