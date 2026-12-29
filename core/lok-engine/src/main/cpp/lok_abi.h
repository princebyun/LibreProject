#pragma once

#include <jni.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Upstream LibreOfficeKit C ABI declarations pinned to LibreOffice/core tag libreoffice-26.2.7.3
 * (include/LibreOfficeKit/LibreOfficeKit.h & LibreOfficeKitEnums.h).
 * Used at runtime via dlopen("liblo-native-code.so") without hard link coupling.
 */

typedef void (*LibreOfficeKitCallback)(int nType, const char* pPayload, void* pData);

typedef struct _LibreOfficeKit LibreOfficeKit;
typedef struct _LibreOfficeKitClass LibreOfficeKitClass;
typedef struct _LibreOfficeKitDocument LibreOfficeKitDocument;
typedef struct _LibreOfficeKitDocumentClass LibreOfficeKitDocumentClass;

#define LIBREOFFICEKIT_HAS_MEMBER(strct, member, nSize) \
    (offsetof(strct, member) < (nSize))

#define LIBREOFFICEKIT_HAS(pKit, member) \
    ((pKit) != nullptr && (pKit)->pClass != nullptr && \
     LIBREOFFICEKIT_HAS_MEMBER(LibreOfficeKitClass, member, (pKit)->pClass->nSize) && \
     (pKit)->pClass->member != nullptr)

#define LIBREOFFICEKIT_DOCUMENT_HAS(pDoc, member) \
    ((pDoc) != nullptr && (pDoc)->pClass != nullptr && \
     LIBREOFFICEKIT_HAS_MEMBER(LibreOfficeKitDocumentClass, member, (pDoc)->pClass->nSize) && \
     (pDoc)->pClass->member != nullptr)

struct _LibreOfficeKit {
    LibreOfficeKitClass* pClass;
};

struct _LibreOfficeKitDocument {
    LibreOfficeKitDocumentClass* pClass;
};

struct _LibreOfficeKitClass {
    size_t nSize;
    void (*destroy)(LibreOfficeKit* pThis);
    LibreOfficeKitDocument* (*documentLoad)(LibreOfficeKit* pThis, const char* pURL);
    char* (*getError)(LibreOfficeKit* pThis);
    LibreOfficeKitDocument* (*documentLoadWithOptions)(
        LibreOfficeKit* pThis,
        const char* pURL,
        const char* pOptions);
    void (*freeError)(char* pFree);
    void (*registerCallback)(
        LibreOfficeKit* pThis,
        LibreOfficeKitCallback pCallback,
        void* pData);
    char* (*getFilterTypes)(LibreOfficeKit* pThis);
    void (*setOptionalFeatures)(LibreOfficeKit* pThis, unsigned long long features);
    void (*setDocumentPassword)(
        LibreOfficeKit* pThis,
        const char* pURL,
        const char* pPassword);
    char* (*getVersionInfo)(LibreOfficeKit* pThis);
    int (*runMacro)(LibreOfficeKit* pThis, const char* pURL);
    bool (*signDocument)(
        LibreOfficeKit* pThis,
        const char* pUrl,
        const unsigned char* pCertificateBinary,
        const int nCertificateBinarySize,
        const unsigned char* pPrivateKeyBinary,
        const int nPrivateKeyBinarySize);
    void (*runLoop)(LibreOfficeKit* pThis, void* pPollCallback, void* pWakeCallback, void* pData);
    // Present in LibreOffice 26.2.x (pinned version libreoffice-26.2.7.3).
    void (*sendDialogEvent)(
        LibreOfficeKit* pThis,
        unsigned long long int nLOKWindowId,
        const char* pArguments);
    void (*setOption)(LibreOfficeKit* pThis, const char* pOption, const char* pValue);
    void (*dumpState)(LibreOfficeKit* pThis, const char* pOptions, char** pState);
    char* (*extractRequest)(LibreOfficeKit* pThis, const char* pFilePath);
    void (*trimMemory)(LibreOfficeKit* pThis, int nTarget);
    void* startURP;
    void* stopURP;
    void* joinThreads;
    void* startThreads;
    void* setForkedChild;
    void* extractDocumentStructureRequest;
    void* registerAnyInputCallback;
    int (*getDocsCount)(LibreOfficeKit* pThis);
};

struct _LibreOfficeKitDocumentClass {
    size_t nSize;
    void (*destroy)(LibreOfficeKitDocument* pThis);
    int (*saveAs)(
        LibreOfficeKitDocument* pThis,
        const char* pUrl,
        const char* pFormat,
        const char* pFilterOptions);
    int (*getDocumentType)(LibreOfficeKitDocument* pThis);
    int (*getParts)(LibreOfficeKitDocument* pThis);
    char* (*getPartPageRectangles)(LibreOfficeKitDocument* pThis);
    int (*getPart)(LibreOfficeKitDocument* pThis);
    void (*setPart)(LibreOfficeKitDocument* pThis, int nPart);
    char* (*getPartName)(LibreOfficeKitDocument* pThis, int nPart);
    void (*setPartMode)(LibreOfficeKitDocument* pThis, int nMode);
    void (*paintTile)(
        LibreOfficeKitDocument* pThis,
        unsigned char* pBuffer,
        const int nCanvasWidth,
        const int nCanvasHeight,
        const int nTilePosX,
        const int nTilePosY,
        const int nTileWidth,
        const int nTileHeight);
    int (*getTileMode)(LibreOfficeKitDocument* pThis);
    void (*getDocumentSize)(LibreOfficeKitDocument* pThis, long* pWidth, long* pHeight);
    void (*initializeForRendering)(LibreOfficeKitDocument* pThis, const char* pArguments);
    void (*registerCallback)(
        LibreOfficeKitDocument* pThis,
        LibreOfficeKitCallback pCallback,
        void* pData);
    void (*postKeyEvent)(LibreOfficeKitDocument* pThis, int nType, int nCharCode, int nKeyCode);
    void (*postMouseEvent)(
        LibreOfficeKitDocument* pThis,
        int nType,
        int nX,
        int nY,
        int nCount,
        int nButtons,
        int nModifier);
    void (*postUnoCommand)(
        LibreOfficeKitDocument* pThis,
        const char* pCommand,
        const char* pArguments,
        bool bNotifyWhenFinished);
    void (*setTextSelection)(LibreOfficeKitDocument* pThis, int nType, int nX, int nY);
    char* (*getTextSelection)(
        LibreOfficeKitDocument* pThis,
        const char* pMimeType,
        char** pUsedMimeType);
    bool (*paste)(LibreOfficeKitDocument* pThis, const char* pMimeType, const char* pData, size_t nSize);
    void (*setGraphicSelection)(LibreOfficeKitDocument* pThis, int nType, int nX, int nY);
    void (*resetSelection)(LibreOfficeKitDocument* pThis);
    char* (*getCommandValues)(LibreOfficeKitDocument* pThis, const char* pCommand);
    void (*setClientZoom)(
        LibreOfficeKitDocument* pThis,
        int nTilePixelWidth,
        int nTilePixelHeight,
        int nTileTwipWidth,
        int nTileTwipHeight);
    void (*setClientVisibleArea)(
        LibreOfficeKitDocument* pThis,
        int nX,
        int nY,
        int nWidth,
        int nHeight);
    int (*createView)(LibreOfficeKitDocument* pThis);
    void (*destroyView)(LibreOfficeKitDocument* pThis, int nId);
    void (*setView)(LibreOfficeKitDocument* pThis, int nId);
    int (*getView)(LibreOfficeKitDocument* pThis);
    int (*getViewsCount)(LibreOfficeKitDocument* pThis);
    unsigned char* (*renderFont)(
        LibreOfficeKitDocument* pThis,
        const char* pFontName,
        const char* pChar,
        int* pFontWidth,
        int* pFontHeight);
    char* (*getPartHash)(LibreOfficeKitDocument* pThis, int nPart);
    void (*paintPartTile)(
        LibreOfficeKitDocument* pThis,
        unsigned char* pBuffer,
        const int nPart,
        const int nMode,
        const int nCanvasWidth,
        const int nCanvasHeight,
        const int nTilePosX,
        const int nTilePosY,
        const int nTileWidth,
        const int nTileHeight);
    /** Ids of this document's views (not every document's): `getViewsCount` entries. */
    bool (*getViewIds)(LibreOfficeKitDocument* pThis, int* pArray, size_t nSize);
    // Slots declared to keep exact upstream libreoffice-26.2.7.3 offsets.
    void* setOutlineState;
    void* paintWindow;
    void* postWindow;
    void* postWindowKeyEvent;
    void* postWindowMouseEvent;
    void* setViewLanguage;
    void (*postWindowExtTextInputEvent)(
        LibreOfficeKitDocument* pThis,
        unsigned nWindowId,
        int nType,
        const char* pText);
    char* (*getPartInfo)(LibreOfficeKitDocument* pThis, int nPart);
    void* paintWindowDPI;
    void* insertCertificate;
    void* addCertificate;
    int (*getSignatureState)(LibreOfficeKitDocument* pThis);
    void* renderShapeSelection;
    void* postWindowGestureEvent;
    void* createViewWithOptions;
    void (*selectPart)(LibreOfficeKitDocument* pThis, int nPart, int nSelect);
    void (*moveSelectedParts)(LibreOfficeKitDocument* pThis, int nPosition, bool bDuplicate);
    void* resizeWindow;
    void* getClipboard;
    int (*setClipboard)(
        LibreOfficeKitDocument* pThis,
        const size_t nInCount,
        const char** pInMimeTypes,
        const size_t* pInSizes,
        const char** pInStreams);
    void* getSelectionType;
    void* removeTextContext;
    void (*sendDialogEvent)(
        LibreOfficeKitDocument* pThis,
        unsigned long long int nLOKWindowId,
        const char* pArguments);
    // Slots 58..73 matching upstream libreoffice-26.2.7.3 (verified against desktop_lib ABI test).
    void* renderFontOrientation;
    void* paintWindowForView;
    void* completeFunction;
    void* setWindowTextSelection;
    void* sendFormFieldEvent;
    void* setBlockedCommandList;
    void* renderSearchResult;
    void (*sendContentControlEvent)(LibreOfficeKitDocument* pThis, const char* pArguments);
    void* getSelectionTypeAndText;
    void* getDataArea;
    void* getEditMode;
    void* setViewTimezone;
    void* setAccessibilityState;
    void* getA11yFocusedParagraph;
    void* getA11yCaretPosition;
    void (*setViewReadOnly)(LibreOfficeKitDocument* pThis, int nId, const bool readOnly);
};

typedef LibreOfficeKit* (*LokInit2Fn)(const char* pInstallPath, const char* pUserProfileUrl);
typedef LibreOfficeKit* (*LokInitFn)(const char* pInstallPath);
typedef jboolean (*LokAndroidInitFn)(
    JNIEnv* env,
    jstring dataDir,
    jstring cacheDir,
    jstring apkFile,
    jobject assetManager);
typedef void (*LokSetJavaVmFn)(JavaVM* vm);

// Document types matching upstream LibreOfficeKitDocumentType (libreoffice-26.2.7.3).
constexpr int LOK_DOCTYPE_TEXT = 0;
constexpr int LOK_DOCTYPE_SPREADSHEET = 1;
constexpr int LOK_DOCTYPE_PRESENTATION = 2;
constexpr int LOK_DOCTYPE_DRAWING = 3;
constexpr int LOK_DOCTYPE_OTHER = 4;

// Values matching upstream include/LibreOfficeKit/LibreOfficeKitEnums.h (libreoffice-26.2.7.3).
constexpr int LOK_CALLBACK_INVALIDATE_TILES = 0;
constexpr int LOK_CALLBACK_INVALIDATE_VISIBLE_CURSOR = 1;
constexpr int LOK_CALLBACK_TEXT_SELECTION = 2;
constexpr int LOK_CALLBACK_TEXT_SELECTION_START = 3;
constexpr int LOK_CALLBACK_TEXT_SELECTION_END = 4;
constexpr int LOK_CALLBACK_CURSOR_VISIBLE = 5;
constexpr int LOK_CALLBACK_GRAPHIC_SELECTION = 6;
constexpr int LOK_CALLBACK_STATE_CHANGED = 8;
constexpr int LOK_CALLBACK_STATUS_INDICATOR_START = 9;
constexpr int LOK_CALLBACK_STATUS_INDICATOR_SET_VALUE = 10;
constexpr int LOK_CALLBACK_STATUS_INDICATOR_FINISH = 11;
constexpr int LOK_CALLBACK_SEARCH_NOT_FOUND = 12;
constexpr int LOK_CALLBACK_DOCUMENT_SIZE_CHANGED = 13;
constexpr int LOK_CALLBACK_SET_PART = 14;
constexpr int LOK_CALLBACK_SEARCH_RESULT_SELECTION = 15;
constexpr int LOK_CALLBACK_UNO_COMMAND_RESULT = 16;
constexpr int LOK_CALLBACK_CELL_CURSOR = 17;
constexpr int LOK_CALLBACK_CELL_FORMULA = 19;
constexpr int LOK_CALLBACK_DOCUMENT_PASSWORD = 20;
constexpr int LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 21;
constexpr int LOK_CALLBACK_COMMENT = 32;
constexpr int LOK_CALLBACK_INVALIDATE_HEADER = 33;
constexpr int LOK_CALLBACK_CELL_ADDRESS = 34;
constexpr int LOK_CALLBACK_VALIDITY_LIST_BUTTON = 37;
constexpr int LOK_CALLBACK_CONTEXT_CHANGED = 39;
constexpr int LOK_CALLBACK_CELL_SELECTION_AREA = 42;
constexpr int LOK_CALLBACK_CELL_AUTO_FILL_AREA = 43;
constexpr int LOK_CALLBACK_JSDIALOG = 46;
constexpr int LOK_CALLBACK_INVALIDATE_SHEET_GEOMETRY = 50;
constexpr int LOK_CALLBACK_CONTENT_CONTROL = 55;

constexpr int LOK_TILEMODE_RGBA = 0;
constexpr int LOK_TILEMODE_BGRA = 1;

constexpr unsigned long long LOK_FEATURE_DOCUMENT_PASSWORD = 1ULL << 0;
constexpr unsigned long long LOK_FEATURE_DOCUMENT_PASSWORD_TO_MODIFY = 1ULL << 1;
constexpr unsigned long long LOK_FEATURE_PART_IN_INVALIDATION_CALLBACK = 1ULL << 2;
constexpr unsigned long long LOK_FEATURE_NO_TILED_ANNOTATIONS = 1ULL << 3;

// Upstream LibreOfficeKitExtTextInputType: TEXTINPUT=0, TEXTINPUT_POS=1, TEXTINPUT_END=2.
constexpr int LOK_EXT_TEXTINPUT = 0;
constexpr int LOK_EXT_TEXTINPUT_POS = 1;
constexpr int LOK_EXT_TEXTINPUT_END = 2;

#ifdef __cplusplus
}

// Compile-time vtable slot layout guards matching LibreOffice/core tag libreoffice-26.2.7.3 (64-bit LP64).
static_assert(offsetof(_LibreOfficeKitClass, runLoop) == 13 * sizeof(void*), "runLoop slot mismatch");
static_assert(offsetof(_LibreOfficeKitClass, sendDialogEvent) == 14 * sizeof(void*), "Office::sendDialogEvent slot mismatch");
static_assert(offsetof(_LibreOfficeKitClass, trimMemory) == 18 * sizeof(void*), "Office::trimMemory slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, paintPartTile) == 33 * sizeof(void*), "Document::paintPartTile slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, postWindowExtTextInputEvent) == 41 * sizeof(void*), "Document::postWindowExtTextInputEvent slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, selectPart) == 50 * sizeof(void*), "Document::selectPart slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, moveSelectedParts) == 51 * sizeof(void*), "Document::moveSelectedParts slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, sendDialogEvent) == 57 * sizeof(void*), "Document::sendDialogEvent slot mismatch");
static_assert(offsetof(_LibreOfficeKitDocumentClass, setViewReadOnly) == 73 * sizeof(void*), "Document::setViewReadOnly slot mismatch");
#endif
