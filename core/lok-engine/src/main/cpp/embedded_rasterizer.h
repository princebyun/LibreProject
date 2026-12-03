#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace libre {

enum class EmbeddedDocFamily : int32_t {
    WRITER = 0,
    CALC = 1,
    IMPRESS = 2,
    DRAW = 3,
    MATH = 4,
    BASE = 5,
};

struct EmbeddedPartModel {
    std::string name;
    std::vector<std::string> lines;
};

struct EmbeddedDocumentModel {
    EmbeddedDocFamily family = EmbeddedDocFamily::WRITER;
    std::string title;
    int64_t widthTwips = 11906;   // A4 width
    int64_t heightTwips = 16838;  // A4 height
    std::vector<EmbeddedPartModel> parts;
};

/**
 * Pure C++20 high-speed RGBA_8888 tile rasterizer that paints directly into locked
 * AHardwareBuffer GPU shared memory when liblo-native-code.so is not yet bundled.
 * Renders seamless multi-tile Writer pages, Calc grids, Impress slides, and Math/Draw canvases.
 */
class EmbeddedTileRasterizer {
public:
    static void renderTile(
        const EmbeddedDocumentModel& doc,
        int32_t partIndex,
        uint32_t* pixelsRgba,
        int32_t pixelWidth,
        int32_t pixelHeight,
        int32_t stridePixels,
        int64_t tilePosXTwips,
        int64_t tilePosYTwips,
        int64_t tileWidthTwips,
        int64_t tileHeightTwips);
};

}  // namespace libre
