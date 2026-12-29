#include <android/bitmap.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <malloc.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdlib>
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
jobject gAssetManagerGlobalRef = nullptr;
jmethodID gOnNativeCallbackMethod = nullptr;

std::mutex gRuntimeMutex;
void* gLoDlHandle = nullptr;
LibreOfficeKit* gLokOffice = nullptr;
bool gUsingFullLok = false;
bool gAndroidBootstrapDone = false;
std::string gLastInitError;
std::string gLastNativeError;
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
    bool openedReadOnly = false;
    /** The LOK view this document was loaded into, or -1 when unknown (embedded preview). */
    int lokViewId = -1;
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

void freeLokString(char* ptr) {
    if (!ptr) return;
    if (LIBREOFFICEKIT_HAS(gLokOffice, freeError)) {
        gLokOffice->pClass->freeError(ptr);
    } else {
        std::free(ptr);
    }
}

/**
 * Makes [holder]'s view LibreOffice's current view. LOK keeps one process-wide "current view":
 * key and mouse events, UNO dispatch (via the desktop's active frame), Calc painting and most
 * getCommandValues queries act on it, not on the LibreOfficeKitDocument they are called on. With
 * two documents open (each in its own task), the last loaded one would otherwise receive the other's
 * input. setView returns early when the view is already current. Caller holds gRuntimeMutex.
 */
void activateView(NativeSessionHolder* holder) {
    if (!holder || holder->lokViewId < 0) return;
    LibreOfficeKitDocument* doc = holder->lokDoc;
    if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, setView)) return;
    if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, getView) && doc->pClass->getView(doc) == holder->lokViewId) return;
    doc->pClass->setView(doc, holder->lokViewId);
}

/** The view LOK created for a freshly loaded [doc]: its own view list first, else the current view. */
int resolveLoadedViewId(LibreOfficeKitDocument* doc) {
    if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, getViewsCount) && LIBREOFFICEKIT_DOCUMENT_HAS(doc, getViewIds)) {
        const int count = doc->pClass->getViewsCount(doc);
        if (count > 0) {
            std::vector<int> ids(static_cast<size_t>(count), -1);
            if (doc->pClass->getViewIds(doc, ids.data(), ids.size()) && ids[0] >= 0) return ids[0];
        }
    }
    return LIBREOFFICEKIT_DOCUMENT_HAS(doc, getView) ? doc->pClass->getView(doc) : -1;
}

/** Looks up [docHandle] under gRuntimeMutex and invokes [fn(NativeSessionHolder*)], or returns [fallback]. */
template <typename R, typename Fn>
R withSession(jlong docHandle, R fallback, Fn&& fn) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return fallback;
    return fn(it->second.get());
}

/** Looks up [docHandle]'s non-null LibreOfficeKitDocument under gRuntimeMutex and invokes [fn(doc)]. */
template <typename R, typename Fn>
R withDoc(jlong docHandle, R fallback, Fn&& fn) {
    return withSession<R>(docHandle, fallback, [&](NativeSessionHolder* holder) -> R {
        if (!holder || !holder->lokDoc) return fallback;
        activateView(holder);
        return fn(holder->lokDoc);
    });
}

template <typename Fn>
void withDocVoid(jlong docHandle, Fn&& fn) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end() || !it->second || !it->second->lokDoc) return;
    activateView(it->second.get());
    fn(it->second->lokDoc);
}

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

/** Converts a LOK-allocated UTF-8 C string to a Java string and releases the native allocation. */
jstring returnLokOwnedString(JNIEnv* env, char* raw) {
    if (!raw) return nullptr;
    jstring result = newJavaString(env, raw);
    freeLokString(raw);
    return result;
}

/**
 * Keeps a native LibreOffice callback thread attached to the JVM for its lifetime so callbacks do
 * not pay AttachCurrentThread / DetachCurrentThread overhead on every notification.
 */
struct ThreadLocalJniAttachment {
    bool attachedByUs = false;

    ~ThreadLocalJniAttachment() {
        if (attachedByUs && gJvm) {
            JNIEnv* check = nullptr;
            if (gJvm->GetEnv(reinterpret_cast<void**>(&check), JNI_VERSION_1_6) == JNI_OK) {
                gJvm->DetachCurrentThread();
            }
        }
    }
};

JNIEnv* getOrAttachJniEnv() {
    if (!gJvm) return nullptr;
    JNIEnv* env = nullptr;
    jint status = gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_OK) {
        return env;
    }
    if (status == JNI_EDETACHED) {
        if (gJvm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return nullptr;
        }
        thread_local ThreadLocalJniAttachment tlsAttachment;
        tlsAttachment.attachedByUs = true;
        return env;
    }
    return nullptr;
}

void emitCallbackToKotlin(
    const std::string& sessionId,
    int32_t viewId,
    int32_t callbackType,
    const char* payload) {
    if (!gJvm || !gBridgeGlobalRef || !gOnNativeCallbackMethod) return;

    JNIEnv* env = getOrAttachJniEnv();
    if (!env) return;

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
    if (!LIBREOFFICEKIT_HAS(gLokOffice, setDocumentPassword)) return;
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
    jstring jDataDir,
    jstring jCacheDir,
    jstring jApkFile,
    jobject jAssetManager,
    jstring jUserProfileDir,
    jstring jTempDir,
    jstring jAllowedExtRefPaths) {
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
        gLastInitError.clear();
        return 0;  // FULL_LIBREOFFICE_KIT
    }
    gLastInitError.clear();

    const std::string libDir = jstringToStdString(env, jNativeLibDir);
    const std::string dataDir = jstringToStdString(env, jDataDir);
    const std::string apkFile = jstringToStdString(env, jApkFile);
    const std::string profileDir = jstringToStdString(env, jUserProfileDir);
    const std::string tempDir = jstringToStdString(env, jTempDir);
    const std::string allowedExtRefPaths = jstringToStdString(env, jAllowedExtRefPaths);
    const std::string candidatePath = libDir.empty()
        ? "liblo-native-code.so"
        : (libDir + "/liblo-native-code.so");

    // If NativeLokBridge already loaded liblo-native-code.so via System.loadLibrary, reuse that
    // handle so its JNI_OnLoad and DT_NEEDED NSS libraries stay in the app linker namespace.
    if (!gLoDlHandle) {
        gLoDlHandle = dlopen("liblo-native-code.so", RTLD_NOLOAD | RTLD_LAZY);
    }
    if (!gLoDlHandle) {
        gLoDlHandle = dlopen("liblo-native-code.so", RTLD_LAZY);
    }
    if (!gLoDlHandle && !libDir.empty()) {
        gLoDlHandle = dlopen(candidatePath.c_str(), RTLD_LAZY);
    }

    if (gLoDlHandle) {
        if (gJvm) {
            auto setJavaVm = reinterpret_cast<LokSetJavaVmFn>(dlsym(gLoDlHandle, "libreofficekit_set_javavm"));
            if (setJavaVm) {
                setJavaVm(gJvm);
            }
        }

        auto androidInit = reinterpret_cast<LokAndroidInitFn>(dlsym(gLoDlHandle, "libreofficekit_initialize"));
        auto init1 = reinterpret_cast<LokInitFn>(dlsym(gLoDlHandle, "libreofficekit_hook"));
        auto init2 = reinterpret_cast<LokInit2Fn>(dlsym(gLoDlHandle, "libreofficekit_hook_2"));

        if (!init1 && !init2) {
            gLastInitError = "liblo-native-code.so missing libreofficekit_hook/libreofficekit_hook_2 symbols";
            LOGE("%s", gLastInitError.c_str());
        } else if (androidInit && jDataDir && jCacheDir && jApkFile && jAssetManager && !dataDir.empty() && !apkFile.empty()) {
            if (!gAndroidBootstrapDone) {
                if (!gAssetManagerGlobalRef) {
                    // Keep the Java AssetManager pinned while native_asset_manager holds its AAssetManager*.
                    gAssetManagerGlobalRef = env->NewGlobalRef(jAssetManager);
                }
                setenv("SAL_LOK_OPTIONS", "compact_fonts", 0);
                // Restrict LOK external document/image references strictly to the working/runtime
                // subdirectories chosen by LokExternalPathPolicy (excluding dataDir root,
                // databases/, shared_prefs/, datastore/, local_documents/, #46) and block
                // unsolicited remote host fetches triggered by document content.
                const std::string effectiveAllowedPaths =
                    !allowedExtRefPaths.empty() ? allowedExtRefPaths : tempDir;
                setenv("LOK_ALLOWED_EXTREF_PATHS", effectiveAllowedPaths.c_str(), 1);
                setenv("LOK_HOST_ALLOWLIST", "", 1);
                // Keep engine temp files under noBackupFilesDir instead of cacheDir (#48).
                if (!tempDir.empty()) {
                    setenv("TMPDIR", tempDir.c_str(), 1);
                    setenv("TEMP", tempDir.c_str(), 1);
                }
                jboolean ok = androidInit(env, jDataDir, jCacheDir, jApkFile, gAssetManagerGlobalRef);
                // It points TMPDIR back at the cache folder, which Android may empty at any time.
                if (!tempDir.empty()) {
                    setenv("TMPDIR", tempDir.c_str(), 1);
                }
                if (ok != JNI_TRUE) {
                    gLastInitError = "libreofficekit_initialize returned false (dataDir=" + dataDir + ", apk=" + apkFile + ")";
                    LOGE("%s", gLastInitError.c_str());
                } else {
                    gAndroidBootstrapDone = true;
                }
            }
            if (gAndroidBootstrapDone) {
                // On Android LibreOffice 26.2.x, passing a non-null userProfileUrl to libreofficekit_hook_2
                // overwrites BRAND_BASE_DIR to <dataDir>, breaking file:///assets/share/registry.
                // Passing <dataDir>/program to libreofficekit_hook (null profile) preserves fundamentalrc's
                // BRAND_BASE_DIR=file:///assets while bootstraprc sets UserInstallation=file://$APP_DATA_DIR.
                const std::string programDir = dataDir + "/program";
                if (init1) {
                    gLokOffice = init1(programDir.c_str());
                } else if (init2) {
                    gLokOffice = init2(programDir.c_str(), nullptr);
                }
                if (!gLokOffice) {
                    gLastInitError = "libreofficekit_hook(" + programDir + ") returned null after Android bootstrap";
                    LOGE("%s", gLastInitError.c_str());
                }
            }
        } else if (androidInit) {
            gLastInitError = "Android bootstrap skipped: missing dataDir/cacheDir/apkFile/AssetManager";
            LOGE("%s", gLastInitError.c_str());
        } else if (init2) {
            gLokOffice = init2(libDir.c_str(), profileDir.empty() ? nullptr : profileDir.c_str());
            if (!gLokOffice) {
                gLastInitError = "libreofficekit_hook_2(" + libDir + ") returned null";
                LOGE("%s", gLastInitError.c_str());
            }
        } else if (init1) {
            gLokOffice = init1(libDir.c_str());
            if (!gLokOffice) {
                gLastInitError = "libreofficekit_hook(" + libDir + ") returned null";
                LOGE("%s", gLastInitError.c_str());
            }
        }
    } else {
        const char* err = dlerror();
        gLastInitError = "dlopen(" + candidatePath + ") failed: " + (err ? err : "unknown error");
        LOGI("%s", gLastInitError.c_str());
    }

    if (gLokOffice != nullptr) {
        gUsingFullLok = true;
        gLastInitError.clear();
        if (LIBREOFFICEKIT_HAS(gLokOffice, registerCallback)) {
            gLokOffice->pClass->registerCallback(gLokOffice, lokOfficeCallbackTrampoline, nullptr);
        }
        if (LIBREOFFICEKIT_HAS(gLokOffice, setOptionalFeatures)) {
            gLokOffice->pClass->setOptionalFeatures(
                gLokOffice,
                LOK_FEATURE_DOCUMENT_PASSWORD |
                    LOK_FEATURE_DOCUMENT_PASSWORD_TO_MODIFY |
                    LOK_FEATURE_PART_IN_INVALIDATION_CALLBACK |
                    LOK_FEATURE_NO_TILED_ANNOTATIONS);
        }
        if (LIBREOFFICEKIT_HAS(gLokOffice, getVersionInfo)) {
            char* versionInfo = gLokOffice->pClass->getVersionInfo(gLokOffice);
            if (versionInfo) {
                LOGI("Initialized full LibreOfficeKit runtime: %s", versionInfo);
                freeLokString(versionInfo);
            } else {
                LOGI("Initialized full LibreOfficeKit runtime from %s", candidatePath.c_str());
            }
        } else {
            LOGI("Initialized full LibreOfficeKit runtime from %s", candidatePath.c_str());
        }
        return 0;  // FULL_LIBREOFFICE_KIT
    }

    gUsingFullLok = false;
    if (gLastInitError.empty()) {
        gLastInitError = "Full LibreOfficeKit initialization did not produce a valid office handle";
    }
    LOGW("liblo-native-code.so not active; fallback runtime is embedded read-only preview (%s)", gLastInitError.c_str());
    return 1;  // EMBEDDED_PREVIEW_ENGINE
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetLastInitError(
    JNIEnv* env,
    jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    if (gLastInitError.empty()) return nullptr;
    return newJavaString(env, gLastInitError.c_str());
}

/** Last native engine error reported by LibreOfficeKit::getError() during load/save (#47). */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetLastNativeError(
    JNIEnv* env,
    jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    if (gLastNativeError.empty()) return nullptr;
    return newJavaString(env, gLastNativeError.c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeOpenDocument(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jSessionId,
    jstring jFilePath,
    jstring jPassword,
    jboolean jReadOnly,
    jstring jLoadOptions,
    jstring jRenderOptions) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);

    const bool readOnlyRequested = (jReadOnly == JNI_TRUE);
    auto holder = std::make_unique<NativeSessionHolder>();
    holder->sessionId = jstringToStdString(env, jSessionId);
    holder->primaryViewId = 0;
    holder->openedReadOnly = readOnlyRequested;

    if (gUsingFullLok && (LIBREOFFICEKIT_HAS(gLokOffice, documentLoadWithOptions) ||
                          LIBREOFFICEKIT_HAS(gLokOffice, documentLoad))) {
        const std::string filePath = jstringToStdString(env, jFilePath);
        PasswordRequest request;
        if (jPassword) {
            request.password = jstringToStdString(env, jPassword);
            request.hasPassword = true;
        }
        gActivePasswordRequest = &request;
        // Never pass "ReadOnly=true" to documentLoadWithOptions: lo_documentLoadWithOptions does not
        // consume a ReadOnly key and forwards unrecognized text verbatim into FilterOptions, which
        // corrupts CSV/TXT import filters. Read-only mode is applied to the view via setViewReadOnly.
        const std::string loadOptions = jLoadOptions ? jstringToStdString(env, jLoadOptions) : std::string();
        if (!loadOptions.empty() && LIBREOFFICEKIT_HAS(gLokOffice, documentLoadWithOptions)) {
            // CSV/TSV only: without options the engine asks for them in a dialog that is not bundled.
            holder->lokDoc = gLokOffice->pClass->documentLoadWithOptions(
                gLokOffice,
                filePath.c_str(),
                loadOptions.c_str());
        } else if (LIBREOFFICEKIT_HAS(gLokOffice, documentLoad)) {
            holder->lokDoc = gLokOffice->pClass->documentLoad(gLokOffice, filePath.c_str());
        } else {
            holder->lokDoc = gLokOffice->pClass->documentLoadWithOptions(
                gLokOffice,
                filePath.c_str(),
                nullptr);
        }
        gActivePasswordRequest = nullptr;
        if (!holder->lokDoc) {
            if (request.timesAsked > 0) {
                const bool wrong = request.hasPassword;
                LOGW("LOK documentLoad needs a %s password", request.toModify ? "to-modify" : "document");
                if (wrong) return request.toModify ? kOpenWrongPasswordToModify : kOpenWrongPassword;
                return request.toModify ? kOpenPasswordToModifyRequired : kOpenPasswordRequired;
            }
            if (LIBREOFFICEKIT_HAS(gLokOffice, getError)) {
                char* err = gLokOffice->pClass->getError(gLokOffice);
                gLastNativeError = err ? std::string(err) : "documentLoad failed";
                LOGE("LOK documentLoad failed for %s: %s", filePath.c_str(), gLastNativeError.c_str());
                freeLokString(err);
            } else {
                gLastNativeError = "documentLoad failed";
                LOGE("LOK documentLoad failed for %s", filePath.c_str());
            }
            return kOpenFailed;
        }
        gLastNativeError.clear();
        // When LOK asks for PASSWORD_TO_MODIFY and receives nullptr (no password or rejected),
        // LibreOffice still loads the document in read-only mode; reflect that accurately to Kotlin.
        if (request.toModify && request.timesAsked > 0 && (!request.hasPassword || request.timesAsked > 1)) {
            holder->openedReadOnly = true;
        }
        // documentLoad leaves the new document's view current; remember it so later calls can
        // switch back to it while another document is open.
        holder->lokViewId = resolveLoadedViewId(holder->lokDoc);
        if (LIBREOFFICEKIT_DOCUMENT_HAS(holder->lokDoc, initializeForRendering)) {
            const std::string renderOptions = jstringToStdString(env, jRenderOptions);
            holder->lokDoc->pClass->initializeForRendering(
                holder->lokDoc, renderOptions.empty() ? nullptr : renderOptions.c_str());
        }
        if (holder->openedReadOnly && holder->lokViewId >= 0 &&
            LIBREOFFICEKIT_DOCUMENT_HAS(holder->lokDoc, setViewReadOnly)) {
            holder->lokDoc->pClass->setViewReadOnly(holder->lokDoc, holder->lokViewId, true);
        }
        if (LIBREOFFICEKIT_DOCUMENT_HAS(holder->lokDoc, registerCallback)) {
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

/** Returns JNI_TRUE when the session was opened read-only (requested or modify-password declined). */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeIsDocumentReadOnly(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle) {
    return withSession<jboolean>(docHandle, JNI_FALSE, [](NativeSessionHolder* holder) {
        return holder->openedReadOnly ? JNI_TRUE : JNI_FALSE;
    });
}

/** Toggles view read-only mode on an already open session via LOK setViewReadOnly (G9). */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetViewReadOnly(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jboolean jReadOnly) {
    return withSession<jboolean>(docHandle, JNI_FALSE, [&](NativeSessionHolder* holder) -> jboolean {
        if (!holder || !holder->lokDoc || holder->lokViewId < 0) return JNI_FALSE;
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(holder->lokDoc, setViewReadOnly)) return JNI_FALSE;
        activateView(holder);
        const bool ro = (jReadOnly == JNI_TRUE);
        holder->lokDoc->pClass->setViewReadOnly(holder->lokDoc, holder->lokViewId, ro);
        holder->openedReadOnly = ro;
        return JNI_TRUE;
    });
}

/** Returns Writer page rectangles ("x, y, w, h; ...") from LOK getPartPageRectangles (G14). */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetPartPageRectangles(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle) {
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getPartPageRectangles)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getPartPageRectangles(doc));
    });
}

/** Returns upstream LibreOfficeKitDocumentType (0..4), or -1 in embedded preview / unknown handle. */
extern "C" JNIEXPORT jint JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetDocumentType(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle) {
    return withDoc<jint>(docHandle, -1, [](LibreOfficeKitDocument* doc) {
        return LIBREOFFICEKIT_DOCUMENT_HAS(doc, getDocumentType)
            ? static_cast<jint>(doc->pClass->getDocumentType(doc))
            : -1;
    });
}

/** Returns LOK part count (> 0), or -1 in embedded preview / unknown handle. */
extern "C" JNIEXPORT jint JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetPartsCount(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle) {
    return withDoc<jint>(docHandle, -1, [](LibreOfficeKitDocument* doc) {
        return LIBREOFFICEKIT_DOCUMENT_HAS(doc, getParts)
            ? static_cast<jint>(doc->pClass->getParts(doc))
            : -1;
    });
}

/** Returns active 0-based part index, or -1 in embedded preview / unknown handle. */
extern "C" JNIEXPORT jint JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetCurrentPart(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle) {
    return withDoc<jint>(docHandle, -1, [](LibreOfficeKitDocument* doc) {
        return LIBREOFFICEKIT_DOCUMENT_HAS(doc, getPart)
            ? static_cast<jint>(doc->pClass->getPart(doc))
            : -1;
    });
}

/** Returns part name from LOK, or null in embedded preview / unknown handle. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetPartName(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex) {
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getPartName)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getPartName(doc, static_cast<int>(partIndex)));
    });
}

/** Returns part hash from LOK, or null in embedded preview / unknown handle. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetPartHash(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex) {
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getPartHash)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getPartHash(doc, static_cast<int>(partIndex)));
    });
}

/** JSON about one sheet or slide (visible, protected, view mode, ...) from LOK, or null. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetPartInfo(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex) {
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getPartInfo)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getPartInfo(doc, static_cast<int>(partIndex)));
    });
}

/** Shows slides (LOK_PARTMODE_SLIDES, 0) or their notes pages (LOK_PARTMODE_NOTES, 1). */
extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetPartMode(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint partMode) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setPartMode)) {
            doc->pClass->setPartMode(doc, static_cast<int>(partMode));
        }
    });
}

/** Queries LOK getCommandValues(command) (e.g. .uno:ViewRowColumnHeaders, .uno:CharFontName), or null. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetCommandValues(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jCommand) {
    const std::string cmd = jstringToStdString(env, jCommand);
    if (cmd.empty()) return nullptr;
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getCommandValues)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getCommandValues(doc, cmd.c_str()));
    });
}

/** `[widthTwips, heightTwips]` from the full LOK runtime, or null (embedded preview, unknown handle). */
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetDocumentSize(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle) {
    return withDoc<jlongArray>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jlongArray {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getDocumentSize)) return nullptr;
        long width = 0;
        long height = 0;
        doc->pClass->getDocumentSize(doc, &width, &height);
        if (width <= 0 || height <= 0) return nullptr;
        jlongArray result = env->NewLongArray(2);
        if (!result) return nullptr;
        const jlong values[2] = {static_cast<jlong>(width), static_cast<jlong>(height)};
        env->SetLongArrayRegion(result, 0, 2, values);
        return result;
    });
}

namespace {

void paintLokTileIntoRgba(
    LibreOfficeKitDocument* doc,
    int partIndex,
    int editMode,
    int tilePosXTwips,
    int tilePosYTwips,
    int tileWidthTwips,
    int tileHeightTwips,
    int width,
    int height,
    size_t dstRowBytes,
    unsigned char* dstPixels) {
    const size_t tightRowBytes = static_cast<size_t>(width) * 4;
    const bool packed = dstRowBytes == tightRowBytes;
    std::vector<unsigned char> scratch;
    unsigned char* canvas = dstPixels;
    if (!packed) {
        scratch.resize(tightRowBytes * static_cast<size_t>(height));  // value-initialised to 0
        canvas = scratch.data();
    } else {
        // LOK leaves pixels outside pages/slides untouched, and tile buffers are recycled from a pool:
        // clear to transparent so stale content from an earlier tile never shows through.
        std::memset(canvas, 0, tightRowBytes * static_cast<size_t>(height));
    }

    if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, paintPartTile)) {
        // The 4th argument is the view to paint: 0 slides, 1 master slides, 2 notes pages. Any other
        // than the current one makes the engine switch views and back for every tile.
        doc->pClass->paintPartTile(
            doc, canvas, partIndex, editMode, width, height,
            tilePosXTwips, tilePosYTwips, tileWidthTwips, tileHeightTwips);
    } else {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setPart)) {
            doc->pClass->setPart(doc, partIndex);
        }
        doc->pClass->paintTile(
            doc, canvas, width, height,
            tilePosXTwips, tilePosYTwips, tileWidthTwips, tileHeightTwips);
    }

    // Destination is RGBA_8888; LOK may paint BGRA (its default on most builds).
    const bool swapRedBlue = LIBREOFFICEKIT_DOCUMENT_HAS(doc, getTileMode) &&
        doc->pClass->getTileMode(doc) == LOK_TILEMODE_BGRA;
    for (int y = 0; y < height; ++y) {
        unsigned char* dst = dstPixels + static_cast<size_t>(y) * dstRowBytes;
        if (!packed) {
            std::memcpy(dst, canvas + static_cast<size_t>(y) * tightRowBytes, tightRowBytes);
        }
        if (swapRedBlue) {
            for (int x = 0; x < width; ++x) {
                std::swap(dst[x * 4], dst[x * 4 + 2]);
            }
        }
    }
}

}  // namespace

/** Paints one tile into an ARGB_8888 Bitmap: the tile path on every API level. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePaintTileToBitmap(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex,
    jint editMode,
    jlong tilePosXTwips,
    jlong tilePosYTwips,
    jlong tileWidthTwips,
    jlong tileHeightTwips,
    jobject jBitmap) {
    if (!jBitmap) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it == gSessions.end()) return JNI_FALSE;
    LibreOfficeKitDocument* doc = it->second->lokDoc;
    activateView(it->second.get());
    const bool hasPaintPartTile = LIBREOFFICEKIT_DOCUMENT_HAS(doc, paintPartTile);
    const bool hasPaintTile = LIBREOFFICEKIT_DOCUMENT_HAS(doc, paintTile);
    if (!hasPaintPartTile && !hasPaintTile) return JNI_FALSE;

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, jBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 ||
        info.stride < info.width * 4) {
        return JNI_FALSE;
    }

    void* lockedPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jBitmap, &lockedPixels) != ANDROID_BITMAP_RESULT_SUCCESS || !lockedPixels) {
        LOGE("AndroidBitmap_lockPixels failed");
        return JNI_FALSE;
    }

    paintLokTileIntoRgba(
        doc,
        static_cast<int>(partIndex),
        static_cast<int>(editMode),
        static_cast<int>(tilePosXTwips),
        static_cast<int>(tilePosYTwips),
        static_cast<int>(tileWidthTwips),
        static_cast<int>(tileHeightTwips),
        static_cast<int>(info.width),
        static_cast<int>(info.height),
        static_cast<size_t>(info.stride),
        static_cast<unsigned char*>(lockedPixels));

    AndroidBitmap_unlockPixels(env, jBitmap);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetPart(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setPart)) {
            doc->pClass->setPart(doc, static_cast<int>(partIndex));
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSelectPart(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint partIndex,
    jint selectMode) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, selectPart)) {
            doc->pClass->selectPart(doc, static_cast<int>(partIndex), static_cast<int>(selectMode));
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeMoveSelectedParts(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint position,
    jboolean duplicate) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, moveSelectedParts)) {
            doc->pClass->moveSelectedParts(doc, static_cast<int>(position), duplicate == JNI_TRUE);
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetClientZoom(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint tilePixelWidth,
    jint tilePixelHeight,
    jint tileTwipWidth,
    jint tileTwipHeight) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setClientZoom)) {
            doc->pClass->setClientZoom(
                doc,
                static_cast<int>(tilePixelWidth),
                static_cast<int>(tilePixelHeight),
                static_cast<int>(tileTwipWidth),
                static_cast<int>(tileTwipHeight));
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetClientVisibleArea(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint xTwip,
    jint yTwip,
    jint widthTwip,
    jint heightTwip) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setClientVisibleArea)) {
            doc->pClass->setClientVisibleArea(
                doc,
                static_cast<int>(xTwip),
                static_cast<int>(yTwip),
                static_cast<int>(widthTwip),
                static_cast<int>(heightTwip));
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostUnoCommand(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jCommand,
    jstring jArgsJson,
    jboolean notifyWhenFinished) {
    const std::string cmd = jstringToStdString(env, jCommand);
    const std::string args = jstringToStdString(env, jArgsJson);
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, postUnoCommand)) {
            doc->pClass->postUnoCommand(
                doc,
                cmd.c_str(),
                args.empty() ? nullptr : args.c_str(),
                notifyWhenFinished == JNI_TRUE);
        }
    });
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
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, postMouseEvent)) {
            doc->pClass->postMouseEvent(doc, type, xTwip, yTwip, count, buttons, modifier);
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetTextSelection(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint xTwip,
    jint yTwip) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setTextSelection)) {
            doc->pClass->setTextSelection(doc, type, xTwip, yTwip);
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetGraphicSelection(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint xTwip,
    jint yTwip) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, setGraphicSelection)) {
            doc->pClass->setGraphicSelection(doc, type, xTwip, yTwip);
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostKeyEvent(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong docHandle,
    jint type,
    jint charCode,
    jint keyCode) {
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, postKeyEvent)) {
            doc->pClass->postKeyEvent(doc, type, charCode, keyCode);
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativePostExtTextInput(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jint phase,
    jstring jText) {
    const std::string text = jstringToStdString(env, jText);
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, postWindowExtTextInputEvent)) {
            doc->pClass->postWindowExtTextInputEvent(
                doc,
                0U,
                phase == 0 ? LOK_EXT_TEXTINPUT : LOK_EXT_TEXTINPUT_END,
                text.c_str());
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSendContentControlEvent(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jArgsJson) {
    const std::string args = jstringToStdString(env, jArgsJson);
    withDocVoid(docHandle, [&](LibreOfficeKitDocument* doc) {
        if (LIBREOFFICEKIT_DOCUMENT_HAS(doc, sendContentControlEvent)) {
            doc->pClass->sendContentControlEvent(doc, args.c_str());
        }
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSendDialogEvent(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jlong windowId,
    jstring jArgsJson) {
    std::lock_guard<std::mutex> lock(gRuntimeMutex);
    std::string args = jstringToStdString(env, jArgsJson);
    auto it = gSessions.find(static_cast<int64_t>(docHandle));
    if (it != gSessions.end() && LIBREOFFICEKIT_DOCUMENT_HAS(it->second->lokDoc, sendDialogEvent)) {
        activateView(it->second.get());
        it->second->lokDoc->pClass->sendDialogEvent(
            it->second->lokDoc,
            static_cast<unsigned long long>(windowId),
            args.c_str());
        return;
    }
    if (LIBREOFFICEKIT_HAS(gLokOffice, sendDialogEvent)) {
        gLokOffice->pClass->sendDialogEvent(
            gLokOffice,
            static_cast<unsigned long long>(windowId),
            args.c_str());
        return;
    }
    LOGW("JSDialog event for window %lld not forwarded: engine has no sendDialogEvent slot", static_cast<long long>(windowId));
}

/** The selection as jMimeType, or null when there is none or it has no such form. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeGetTextSelection(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jMimeType) {
    const std::string mimeType = jstringToStdString(env, jMimeType);
    return withDoc<jstring>(docHandle, nullptr, [&](LibreOfficeKitDocument* doc) -> jstring {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, getTextSelection)) return nullptr;
        return returnLokOwnedString(env, doc->pClass->getTextSelection(doc, mimeType.c_str(), nullptr));
    });
}

/** Puts one content in several text formats on the engine's clipboard of this view. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSetClipboard(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jobjectArray jMimeTypes,
    jobjectArray jContents) {
    const auto toStrings = [env](jobjectArray array) {
        std::vector<std::string> strings;
        const jsize count = array ? env->GetArrayLength(array) : 0;
        strings.reserve(static_cast<size_t>(count));
        for (jsize i = 0; i < count; ++i) {
            auto element = static_cast<jstring>(env->GetObjectArrayElement(array, i));
            strings.push_back(jstringToStdString(env, element));
            env->DeleteLocalRef(element);
        }
        return strings;
    };
    const std::vector<std::string> mimeTypes = toStrings(jMimeTypes);
    const std::vector<std::string> contents = toStrings(jContents);
    if (mimeTypes.empty() || mimeTypes.size() != contents.size()) return JNI_FALSE;
    std::vector<const char*> types;
    std::vector<const char*> streams;
    std::vector<size_t> sizes;
    for (size_t i = 0; i < mimeTypes.size(); ++i) {
        types.push_back(mimeTypes[i].c_str());
        streams.push_back(contents[i].data());
        sizes.push_back(contents[i].size());
    }
    return withDoc<jboolean>(docHandle, JNI_FALSE, [&](LibreOfficeKitDocument* doc) -> jboolean {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, setClipboard)) return JNI_FALSE;
        return doc->pClass->setClipboard(doc, types.size(), types.data(), sizes.data(), streams.data()) != 0
            ? JNI_TRUE
            : JNI_FALSE;
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeSaveAs(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong docHandle,
    jstring jTargetPath,
    jstring jFormatFilter,
    jstring jFilterOptions) {
    const std::string target = jstringToStdString(env, jTargetPath);
    const std::string fmt = jstringToStdString(env, jFormatFilter);
    // May hold a password: never log it.
    const std::string options = jstringToStdString(env, jFilterOptions);
    return withDoc<jboolean>(docHandle, JNI_FALSE, [&](LibreOfficeKitDocument* doc) -> jboolean {
        if (!LIBREOFFICEKIT_DOCUMENT_HAS(doc, saveAs)) return JNI_FALSE;
        int ok = doc->pClass->saveAs(
            doc,
            target.c_str(),
            fmt.empty() ? nullptr : fmt.c_str(),
            options.empty() ? nullptr : options.c_str());
        if (ok == 0) {
            if (LIBREOFFICEKIT_HAS(gLokOffice, getError)) {
                char* err = gLokOffice->pClass->getError(gLokOffice);
                gLastNativeError = err ? std::string(err) : "saveAs failed";
                LOGE("LOK saveAs failed for %s (fmt=%s): %s", target.c_str(), fmt.c_str(), gLastNativeError.c_str());
                freeLokString(err);
            } else {
                gLastNativeError = "saveAs failed";
            }
        } else {
            gLastNativeError.clear();
        }
        return ok != 0 ? JNI_TRUE : JNI_FALSE;
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_libreproject_core_lok_NativeLokBridge_nativeTrimMemory(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint target) {
    {
        std::lock_guard<std::mutex> lock(gRuntimeMutex);
        if (!LIBREOFFICEKIT_HAS(gLokOffice, trimMemory)) return;
        gLokOffice->pClass->trimMemory(gLokOffice, static_cast<int>(target));
    }
    // What the engine freed stays with the allocator (it only calls glibc's malloc_trim), so hand it
    // back to the system. Before API 28 the option is unknown: mallopt returns 0 and does nothing.
    mallopt(M_PURGE, 0);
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
    if (LIBREOFFICEKIT_DOCUMENT_HAS(holder->lokDoc, destroy)) {
        holder->lokDoc->pClass->destroy(holder->lokDoc);
    }
    gSessions.erase(it);
}
