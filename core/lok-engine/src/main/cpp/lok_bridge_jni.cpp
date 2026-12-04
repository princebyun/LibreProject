#include <android/bitmap.h>
#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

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

// nativeOpenDocument results other than a handle (> 0). Mirrored in NativeLokBridge.kt.
constexpr jlong kOpenFailed = -1;
constexpr jlong kOpenPasswordRequired = -2;
constexpr jlong kOpenPasswordToModifyRequired = -3;
constexpr jlong kOpenWrongPassword = -4;
constexpr jlong kOpenWrongPasswordToModify = -5;

/**
 * One native document. In the embedded preview runtime (no liblo-native-code.so) [lokDoc] stays
 * null: the Kotlin side renders those documents itself and only blits the result here.
 */
struct NativeSessionHolder {
    std::string sessionId;
    int32_t primaryViewId = 0;
    LibreOfficeKitDocument* lokDoc = nullptr;
};

std::unordered_map<int64_t, std::unique_ptr<NativeSessionHolder>> gSessions;

/** Password answer for the documentLoad call in progress (set and read under gRuntimeMutex). */
struct PasswordRequest {
    std::string password;
    bool hasPassword = false;
    int timesAsked = 0;
    bool toModify = false;
};
PasswordRequest* gActivePasswordRequest = nullptr;

void appendUtf8(std::string& out, uint32_t cp) {
    if (cp < 0x80) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp < 0x10000) {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

/**
 * Standard UTF-8 for LibreOfficeKit. GetStringUTFChars would return JNI "modified UTF-8", which
 * encodes emoji and other supplementary characters as two 3-byte surrogates that LOK cannot read.
 */
std::string jstringToStdString(JNIEnv* env, jstring input) {
    if (!input) return "";
    const jsize length = env->GetStringLength(input);
    const jchar* chars = env->GetStringChars(input, nullptr);
    if (!chars) return "";
    std::string result;
    result.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
            ++i;
        } else if (cp >= 0xD800 && cp <= 0xDFFF) {
            cp = 0xFFFD;  // unpaired surrogate
        }
        appendUtf8(result, cp);
    }
    env->ReleaseStringChars(input, chars);
    return result;
}

/**
 * Builds a Java string from standard (possibly invalid) UTF-8. NewStringUTF only accepts modified
 * UTF-8 and aborts the process under CheckJNI on 4-byte sequences (emoji) LOK callbacks may carry.
 */
jstring newJavaString(JNIEnv* env, const char* utf8) {
    std::u16string units;
    if (utf8) {
        const auto* s = reinterpret_cast<const unsigned char*>(utf8);
        const size_t n = std::strlen(utf8);
        units.reserve(n);
        size_t i = 0;
        while (i < n) {
            const unsigned char c = s[i];
            uint32_t cp = 0xFFFD;
            size_t len = 1;
            uint32_t minCp = 0;
            if (c < 0x80) {
                cp = c;
            } else if ((c & 0xE0) == 0xC0) {
                len = 2; cp = c & 0x1F; minCp = 0x80;
            } else if ((c & 0xF0) == 0xE0) {
                len = 3; cp = c & 0x0F; minCp = 0x800;
            } else if ((c & 0xF8) == 0xF0) {
                len = 4; cp = c & 0x07; minCp = 0x10000;
            } else {
                len = 0;  // stray continuation or invalid lead byte
            }
            if (len > 1) {
                bool valid = i + len <= n;
                for (size_t k = 1; valid && k < len; ++k) {
                    if ((s[i + k] & 0xC0) != 0x80) valid = false; else cp = (cp << 6) | (s[i + k] & 0x3F);
                }
                if (!valid || cp < minCp || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
                    cp = 0xFFFD;
                    len = 1;
                }
            }
            if (len == 0) {
                cp = 0xFFFD;
                len = 1;
            }
            if (cp >= 0x10000) {
                cp -= 0x10000;
                units.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
                units.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
            } else {
                units.push_back(static_cast<char16_t>(cp));
            }
            i += len;
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(units.data()), static_cast<jsize>(units.size()));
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

    jstring jSession = newJavaString(env, sessionId.c_str());
    jstring jPayload = newJavaString(env, payload);
    env->CallVoidMethod(
        gBridgeGlobalRef,
        gOnNativeCallbackMethod,
        jSession,
        static_cast<jint>(viewId),
        static_cast<jint>(callbackType),
        jPayload);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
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

/**
 * Office-level callback. LOK asks for a document password synchronously from inside documentLoad
 * (on the thread that called it, which still holds gRuntimeMutex), so it is answered right here:
 * with the caller's password the first time, and with "no password" (cancel) otherwise.
 */
void lokOfficeCallbackTrampoline(int nType, const char* pPayload, void* /*pData*/) {
    if (nType != LOK_CALLBACK_DOCUMENT_PASSWORD && nType != LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY) return;
    if (!gLokOffice || !gLokOffice->pClass || !gLokOffice->pClass->setDocumentPassword) return;
    PasswordRequest* request = gActivePasswordRequest;
    const char* answer = nullptr;
    if (request) {
        request->timesAsked++;
        request->toModify = nType == LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY;
        if (request->hasPassword && request->timesAsked == 1) {
            answer = request->password.c_str();
        }
    }
    gLokOffice->pClass->setDocumentPassword(gLokOffice, pPayload, answer);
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
        if (gLokOffice->pClass && gLokOffice->pClass->registerCallback) {
            gLokOffice->pClass->registerCallback(gLokOffice, lokOfficeCallbackTrampoline, nullptr);
        }
        if (gLokOffice->pClass && gLokOffice->pClass->setOptionalFeatures) {
            gLokOffice->pClass->setOptionalFeatures(
                gLokOffice,
                LOK_FEATURE_DOCUMENT_PASSWORD | LOK_FEATURE_DOCUMENT_PASSWORD_TO_MODIFY);
        }
        LOGI("Initialized full LibreOfficeKit runtime from %s", candidatePath.c_str());
        return 0;  // FULL_LIBREOFFICE_KIT
    }

    gUsingFullLok = false;
    LOGI("liblo-native-code.so not bundled; active runtime is the embedded read-only preview");
    return 1;  // EMBEDDED_PREVIEW_ENGINE
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeOpenDocument(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jSessionId,
    jstring jFilePath,
    jstring jPassword) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);

    auto holder = std::make_unique<NativeSessionHolder>();
    holder->sessionId = jstringToStdString(env, jSessionId);
    holder->primaryViewId = 0;

    if (gUsingFullLok && gLokOffice && gLokOffice->pClass && gLokOffice->pClass->documentLoad) {
        const std::string filePath = jstringToStdString(env, jFilePath);
        PasswordRequest request;
        if (jPassword) {
            request.password = jstringToStdString(env, jPassword);
            request.hasPassword = true;
        }
        gActivePasswordRequest = &request;
        holder->lokDoc = gLokOffice->pClass->documentLoad(gLokOffice, filePath.c_str());
        gActivePasswordRequest = nullptr;
        if (!holder->lokDoc) {
            if (request.timesAsked > 0) {
                const bool wrong = request.hasPassword;
                LOGW("LOK documentLoad needs a %s password", request.toModify ? "to-modify" : "document");
                if (wrong) return request.toModify ? kOpenWrongPasswordToModify : kOpenWrongPassword;
                return request.toModify ? kOpenPasswordToModifyRequired : kOpenPasswordRequired;
            }
            LOGE("LOK documentLoad failed for %s", filePath.c_str());
            return kOpenFailed;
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
    }

    int64_t handle = gNextDocHandle.fetch_add(1);
    gSessions.emplace(handle, std::move(holder));
    return static_cast<jlong>(handle);
}

/** `[widthTwips, heightTwips]` from the full LOK runtime, or null (embedded preview, unknown handle). */
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetDocumentSize(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return nullptr;
    NativeSessionHolder* holder = it->second.get();
    if (!holder->lokDoc || !holder->lokDoc->pClass || !holder->lokDoc->pClass->getDocumentSize) return nullptr;
    long width = 0;
    long height = 0;
    holder->lokDoc->pClass->getDocumentSize(holder->lokDoc, &width, &height);
    if (width <= 0 || height <= 0) return nullptr;
    jlongArray result = env->NewLongArray(2);
    if (!result) return nullptr;
    const jlong values[2] = {static_cast<jlong>(width), static_cast<jlong>(height)};
    env->SetLongArrayRegion(result, 0, 2, values);
    return result;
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
    LibreOfficeKitDocument* doc = holder->lokDoc;
    // Embedded preview documents are rendered on the Kotlin side (nativeBlitBitmapToHardwareBuffer).
    if (!doc || !doc->pClass || (!doc->pClass->paintPartTile && !doc->pClass->paintTile)) return JNI_FALSE;

    AHardwareBuffer* ahb = AHardwareBuffer_fromHardwareBuffer(env, jHardwareBuffer);
    if (!ahb) return JNI_FALSE;

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    if (desc.width == 0 || desc.height == 0 || desc.stride < desc.width) return JNI_FALSE;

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

    const int width = static_cast<int>(desc.width);
    const int height = static_cast<int>(desc.height);
    const size_t tightRowBytes = static_cast<size_t>(width) * 4;
    const size_t bufferRowBytes = static_cast<size_t>(desc.stride) * 4;
    auto* bufferBytes = static_cast<unsigned char*>(lockedPixels);

    // LOK paints a tightly packed width*4 canvas. GPUs that pad rows (stride > width) need a
    // scratch canvas that is then copied row by row, or every row after the first is sheared.
    const bool packed = desc.stride == desc.width;
    std::vector<unsigned char> scratch;
    unsigned char* canvas = bufferBytes;
    if (!packed) {
        scratch.resize(tightRowBytes * static_cast<size_t>(height));
        canvas = scratch.data();
    }

    if (doc->pClass->paintPartTile) {
        doc->pClass->paintPartTile(
            doc, canvas, static_cast<int>(partIndex), width, height,
            static_cast<int>(tilePosXTwips), static_cast<int>(tilePosYTwips),
            static_cast<int>(tileWidthTwips), static_cast<int>(tileHeightTwips));
    } else {
        if (doc->pClass->setPart) {
            doc->pClass->setPart(doc, static_cast<int>(partIndex));
        }
        doc->pClass->paintTile(
            doc, canvas, width, height,
            static_cast<int>(tilePosXTwips), static_cast<int>(tilePosYTwips),
            static_cast<int>(tileWidthTwips), static_cast<int>(tileHeightTwips));
    }

    // The buffer is RGBA_8888; LOK may paint BGRA (its default on most builds).
    const bool swapRedBlue = doc->pClass->getTileMode && doc->pClass->getTileMode(doc) == LOK_TILEMODE_BGRA;
    for (int y = 0; y < height; ++y) {
        unsigned char* dst = bufferBytes + static_cast<size_t>(y) * bufferRowBytes;
        if (!packed) {
            std::memcpy(dst, canvas + static_cast<size_t>(y) * tightRowBytes, tightRowBytes);
        }
        if (swapRedBlue) {
            for (int x = 0; x < width; ++x) {
                std::swap(dst[x * 4], dst[x * 4 + 2]);
            }
        }
    }

    AHardwareBuffer_unlock(ahb, nullptr);
    return JNI_TRUE;
}

/**
 * Copies an ARGB_8888 [jBitmap] (RGBA byte order in memory, like the RGBA_8888 tile buffer) into
 * [jHardwareBuffer], honouring both row strides. Used for tiles the Kotlin side rendered.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeBlitBitmapToHardwareBuffer(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject jBitmap,
    jobject jHardwareBuffer) {
    if (!jBitmap || !jHardwareBuffer) return JNI_FALSE;
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, jBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    AHardwareBuffer* ahb = AHardwareBuffer_fromHardwareBuffer(env, jHardwareBuffer);
    if (!ahb) return JNI_FALSE;
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    if (desc.width == 0 || desc.height == 0 || desc.stride < desc.width) return JNI_FALSE;

    void* srcPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jBitmap, &srcPixels) != ANDROID_BITMAP_RESULT_SUCCESS || !srcPixels) {
        return JNI_FALSE;
    }
    void* dstPixels = nullptr;
    if (AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr, &dstPixels) != 0 || !dstPixels) {
        AndroidBitmap_unlockPixels(env, jBitmap);
        return JNI_FALSE;
    }
    const uint32_t rows = std::min(info.height, desc.height);
    const size_t rowBytes = static_cast<size_t>(std::min(info.width, desc.width)) * 4;
    const size_t dstStrideBytes = static_cast<size_t>(desc.stride) * 4;
    for (uint32_t y = 0; y < rows; ++y) {
        std::memcpy(
            static_cast<unsigned char*>(dstPixels) + y * dstStrideBytes,
            static_cast<const unsigned char*>(srcPixels) + y * static_cast<size_t>(info.stride),
            rowBytes);
    }
    AHardwareBuffer_unlock(ahb, nullptr);
    AndroidBitmap_unlockPixels(env, jBitmap);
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
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetTextSelection(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint xTwip,
    jint yTwip) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->setTextSelection) {
        holder->lokDoc->pClass->setTextSelection(holder->lokDoc, type, xTwip, yTwip);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetGraphicSelection(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint xTwip,
    jint yTwip) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return;
    NativeSessionHolder* holder = it->second.get();
    if (holder->lokDoc && holder->lokDoc->pClass && holder->lokDoc->pClass->setGraphicSelection) {
        holder->lokDoc->pClass->setGraphicSelection(holder->lokDoc, type, xTwip, yTwip);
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
    // Upstream LibreOfficeKit (master) exposes no sendDialogEvent entry point in either vtable; the
    // earlier declaration sat in the office vtable and shifted every later slot. Until the bundled
    // LibreOffice version is pinned and its entry point verified, dialog events are not forwarded.
    (void)env;
    (void)jArgsJson;
    LOGW("JSDialog event for window %lld not forwarded: no verified LOK entry point", static_cast<long long>(windowId));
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
    // Embedded preview documents are saved (copied) on the Kotlin side; nothing was written here.
    return JNI_FALSE;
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
