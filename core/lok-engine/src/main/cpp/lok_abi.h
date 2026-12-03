#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Upstream LibreOfficeKit C ABI declarations matching LibreOffice/core
 * include/LibreOfficeKit/LibreOfficeKit.h & LibreOfficeKitEnums.h.
 * Used at runtime via dlopen("liblo-native-code.so") without hard link coupling.
 */

typedef void (*LibreOfficeKitCallback)(int nType, const char* pPayload, void* pData);

typedef struct _LibreOfficeKit LibreOfficeKit;
typedef struct _LibreOfficeKitClass LibreOfficeKitClass;
typedef struct _LibreOfficeKitDocument LibreOfficeKitDocument;
typedef struct _LibreOfficeKitDocumentClass LibreOfficeKitDocumentClass;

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
    void (*setOptionalFeatures)(LibreOfficeKit* pThis, uint64_t features);
    void (*setDocumentPassword)(
        LibreOfficeKit* pThis,
        const char* pURL,
        const char* pPassword);
    char* (*getVersionInfo)(LibreOfficeKit* pThis);
    int (*runMacro)(LibreOfficeKit* pThis, const char* pURL);
    int (*signDocument)(
        LibreOfficeKit* pThis,
        const char* pUrl,
        const unsigned char* pCertificateBinary,
        const int nCertificateBinarySize,
        const unsigned char* pPrivateKeyBinary,
        const int nPrivateKeyBinarySize);
    void (*runLoop)(LibreOfficeKit* pThis, void* pPollCallback, void* pWakeCallback, void* pData);
    void (*sendDialogEvent)(
        LibreOfficeKit* pThis,
        unsigned long long nWindowId,
        const char* pArguments);
    void (*setOption)(LibreOfficeKit* pThis, const char* pOption, const char* pValue);
    void (*dumpState)(LibreOfficeKit* pThis, const char* pOptions, char** pState);
    void (*extractRequest)(LibreOfficeKit* pThis, const char* pFilePath);
    void (*trimMemory)(LibreOfficeKit* pThis, int nTarget);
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
    int (*paste)(LibreOfficeKitDocument* pThis, const char* pMimeType, const char* pData, size_t nSize);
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
    void (*renderFont)(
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
        const int nCanvasWidth,
        const int nCanvasHeight,
        const int nTilePosX,
        const int nTilePosY,
        const int nTileWidth,
        const int nTileHeight);
    void (*postWindowExtTextInputEvent)(
        LibreOfficeKitDocument* pThis,
        unsigned nWindowId,
        int nType,
        const char* pText);
};

typedef LibreOfficeKit* (*LokInit2Fn)(const char* pInstallPath, const char* pUserProfileUrl);
typedef LibreOfficeKit* (*LokInitFn)(const char* pInstallPath);

constexpr int LOK_CALLBACK_INVALIDATE_TILES = 0;
constexpr int LOK_CALLBACK_INVALIDATE_VISIBLE_CURSOR = 1;
constexpr int LOK_CALLBACK_TEXT_SELECTION = 2;
constexpr int LOK_CALLBACK_TEXT_SELECTION_START = 3;
constexpr int LOK_CALLBACK_TEXT_SELECTION_END = 4;
constexpr int LOK_CALLBACK_CURSOR_VISIBLE = 5;
constexpr int LOK_CALLBACK_GRAPHIC_SELECTION = 6;
constexpr int LOK_CALLBACK_STATE_CHANGED = 8;
constexpr int LOK_CALLBACK_DOCUMENT_SIZE_CHANGED = 13;
constexpr int LOK_CALLBACK_SET_PART = 14;
constexpr int LOK_CALLBACK_SEARCH_RESULT_SELECTION = 16;
constexpr int LOK_CALLBACK_CELL_CURSOR = 21;
constexpr int LOK_CALLBACK_CELL_FORMULA = 22;
constexpr int LOK_CALLBACK_DOCUMENT_PASSWORD = 23;
constexpr int LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 24;
constexpr int LOK_CALLBACK_CONTEXT_CHANGED = 25;
constexpr int LOK_CALLBACK_JSDIALOG = 50;

constexpr int LOK_EXT_TEXTINPUT = 0;
constexpr int LOK_EXT_TEXTINPUT_END = 1;

#ifdef __cplusplus
}
#endif
