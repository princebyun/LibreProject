#include "embedded_rasterizer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace libre {
namespace {

constexpr uint32_t packRgba(uint8_t r, uint8_t g, uint8_t b, uint8_t a = 255) {
    return (static_cast<uint32_t>(a) << 24) |
           (static_cast<uint32_t>(b) << 16) |
           (static_cast<uint32_t>(g) << 8) |
           static_cast<uint32_t>(r);
}

constexpr uint32_t kDeskBg = packRgba(236, 239, 241);
constexpr uint32_t kPaperWhite = packRgba(255, 255, 255);
constexpr uint32_t kPaperBorder = packRgba(198, 204, 210);
constexpr uint32_t kShadowColor = packRgba(208, 214, 220);
constexpr uint32_t kTextPrimary = packRgba(28, 34, 40);
constexpr uint32_t kTextMuted = packRgba(102, 112, 124);
constexpr uint32_t kGridLine = packRgba(214, 221, 228);
constexpr uint32_t kGridHeaderBg = packRgba(241, 245, 249);
constexpr uint32_t kWriterAccent = packRgba(26, 106, 196);
constexpr uint32_t kCalcAccent = packRgba(24, 128, 56);
constexpr uint32_t kImpressAccent = packRgba(217, 83, 30);
constexpr uint32_t kDrawAccent = packRgba(179, 116, 0);
constexpr uint32_t kMathAccent = packRgba(69, 90, 100);
constexpr uint32_t kBaseAccent = packRgba(123, 44, 191);

// Compact 5x7 ASCII bitmap font (codes 32..126) for crisp zero-dependency native C++ rasterization.
static const uint8_t kFont5x7[95][5] = {
    {0x00, 0x00, 0x00, 0x00, 0x00}, // ' '
    {0x00, 0x00, 0x5F, 0x00, 0x00}, // '!'
    {0x00, 0x07, 0x00, 0x07, 0x00}, // '"'
    {0x14, 0x7F, 0x14, 0x7F, 0x14}, // '#'
    {0x24, 0x2A, 0x7F, 0x2A, 0x12}, // '$'
    {0x23, 0x13, 0x08, 0x64, 0x62}, // '%'
    {0x36, 0x49, 0x55, 0x22, 0x50}, // '&'
    {0x00, 0x05, 0x03, 0x00, 0x00}, // '\''
    {0x00, 0x1C, 0x22, 0x41, 0x00}, // '('
    {0x00, 0x41, 0x22, 0x1C, 0x00}, // ')'
    {0x14, 0x08, 0x3E, 0x08, 0x14}, // '*'
    {0x08, 0x08, 0x3E, 0x08, 0x08}, // '+'
    {0x00, 0x50, 0x30, 0x00, 0x00}, // ','
    {0x08, 0x08, 0x08, 0x08, 0x08}, // '-'
    {0x00, 0x60, 0x60, 0x00, 0x00}, // '.'
    {0x20, 0x10, 0x08, 0x04, 0x02}, // '/'
    {0x3E, 0x51, 0x49, 0x45, 0x3E}, // '0'
    {0x00, 0x42, 0x7F, 0x40, 0x00}, // '1'
    {0x42, 0x61, 0x51, 0x49, 0x46}, // '2'
    {0x21, 0x41, 0x45, 0x4B, 0x31}, // '3'
    {0x18, 0x14, 0x12, 0x7F, 0x10}, // '4'
    {0x27, 0x45, 0x45, 0x45, 0x39}, // '5'
    {0x3C, 0x4A, 0x49, 0x49, 0x30}, // '6'
    {0x01, 0x71, 0x09, 0x05, 0x03}, // '7'
    {0x36, 0x49, 0x49, 0x49, 0x36}, // '8'
    {0x06, 0x49, 0x49, 0x29, 0x1E}, // '9'
    {0x00, 0x36, 0x36, 0x00, 0x00}, // ':'
    {0x00, 0x56, 0x36, 0x00, 0x00}, // ';'
    {0x08, 0x14, 0x22, 0x41, 0x00}, // '<'
    {0x14, 0x14, 0x14, 0x14, 0x14}, // '='
    {0x00, 0x41, 0x22, 0x14, 0x08}, // '>'
    {0x02, 0x01, 0x51, 0x09, 0x06}, // '?'
    {0x32, 0x49, 0x79, 0x41, 0x3E}, // '@'
    {0x7E, 0x11, 0x11, 0x11, 0x7E}, // 'A'
    {0x7F, 0x49, 0x49, 0x49, 0x36}, // 'B'
    {0x3E, 0x41, 0x41, 0x41, 0x22}, // 'C'
    {0x7F, 0x41, 0x41, 0x22, 0x1C}, // 'D'
    {0x7F, 0x49, 0x49, 0x49, 0x41}, // 'E'
    {0x7F, 0x09, 0x09, 0x09, 0x01}, // 'F'
    {0x3E, 0x41, 0x49, 0x49, 0x7A}, // 'G'
    {0x7F, 0x08, 0x08, 0x08, 0x7F}, // 'H'
    {0x00, 0x41, 0x7F, 0x41, 0x00}, // 'I'
    {0x20, 0x40, 0x41, 0x3F, 0x01}, // 'J'
    {0x7F, 0x08, 0x14, 0x22, 0x41}, // 'K'
    {0x7F, 0x40, 0x40, 0x40, 0x40}, // 'L'
    {0x7F, 0x02, 0x0C, 0x02, 0x7F}, // 'M'
    {0x7F, 0x04, 0x08, 0x10, 0x7F}, // 'N'
    {0x3E, 0x41, 0x41, 0x41, 0x3E}, // 'O'
    {0x7F, 0x09, 0x09, 0x09, 0x06}, // 'P'
    {0x3E, 0x41, 0x51, 0x21, 0x5E}, // 'Q'
    {0x7F, 0x09, 0x19, 0x29, 0x46}, // 'R'
    {0x46, 0x49, 0x49, 0x49, 0x31}, // 'S'
    {0x01, 0x01, 0x7F, 0x01, 0x01}, // 'T'
    {0x3F, 0x40, 0x40, 0x40, 0x3F}, // 'U'
    {0x1F, 0x20, 0x40, 0x20, 0x1F}, // 'V'
    {0x3F, 0x40, 0x38, 0x40, 0x3F}, // 'W'
    {0x63, 0x14, 0x08, 0x14, 0x63}, // 'X'
    {0x07, 0x08, 0x70, 0x08, 0x07}, // 'Y'
    {0x61, 0x51, 0x49, 0x45, 0x43}, // 'Z'
    {0x00, 0x7F, 0x41, 0x41, 0x00}, // '['
    {0x02, 0x04, 0x08, 0x10, 0x20}, // '\'
    {0x00, 0x41, 0x41, 0x7F, 0x00}, // ']'
    {0x04, 0x02, 0x01, 0x02, 0x04}, // '^'
    {0x40, 0x40, 0x40, 0x40, 0x40}, // '_'
    {0x00, 0x01, 0x02, 0x04, 0x00}, // '`'
    {0x20, 0x54, 0x54, 0x54, 0x78}, // 'a'
    {0x7F, 0x48, 0x44, 0x44, 0x38}, // 'b'
    {0x38, 0x44, 0x44, 0x44, 0x20}, // 'c'
    {0x38, 0x44, 0x44, 0x48, 0x7F}, // 'd'
    {0x38, 0x54, 0x54, 0x54, 0x18}, // 'e'
    {0x08, 0x7E, 0x09, 0x01, 0x02}, // 'f'
    {0x0C, 0x52, 0x52, 0x52, 0x3E}, // 'g'
    {0x7F, 0x08, 0x04, 0x04, 0x78}, // 'h'
    {0x00, 0x44, 0x7D, 0x40, 0x00}, // 'i'
    {0x20, 0x40, 0x44, 0x3D, 0x00}, // 'j'
    {0x7F, 0x10, 0x28, 0x44, 0x00}, // 'k'
    {0x00, 0x41, 0x7F, 0x40, 0x00}, // 'l'
    {0x7C, 0x04, 0x18, 0x04, 0x78}, // 'm'
    {0x7C, 0x08, 0x04, 0x04, 0x78}, // 'n'
    {0x38, 0x44, 0x44, 0x44, 0x38}, // 'o'
    {0x7C, 0x14, 0x14, 0x14, 0x08}, // 'p'
    {0x08, 0x14, 0x14, 0x18, 0x7C}, // 'q'
    {0x7C, 0x08, 0x04, 0x04, 0x08}, // 'r'
    {0x48, 0x54, 0x54, 0x54, 0x20}, // 's'
    {0x04, 0x3F, 0x44, 0x40, 0x20}, // 't'
    {0x3C, 0x40, 0x40, 0x20, 0x7C}, // 'u'
    {0x1C, 0x20, 0x40, 0x20, 0x1C}, // 'v'
    {0x3C, 0x40, 0x30, 0x40, 0x3C}, // 'w'
    {0x44, 0x28, 0x10, 0x28, 0x44}, // 'x'
    {0x0C, 0x50, 0x50, 0x50, 0x3C}, // 'y'
    {0x44, 0x64, 0x54, 0x4C, 0x44}, // 'z'
    {0x00, 0x08, 0x36, 0x41, 0x00}, // '{'
    {0x00, 0x00, 0x7F, 0x00, 0x00}, // '|'
    {0x00, 0x41, 0x36, 0x08, 0x00}, // '}'
    {0x10, 0x08, 0x08, 0x10, 0x08}, // '~'
};

uint32_t familyAccentColor(EmbeddedDocFamily family) {
    switch (family) {
        case EmbeddedDocFamily::WRITER: return kWriterAccent;
        case EmbeddedDocFamily::CALC: return kCalcAccent;
        case EmbeddedDocFamily::IMPRESS: return kImpressAccent;
        case EmbeddedDocFamily::DRAW: return kDrawAccent;
        case EmbeddedDocFamily::MATH: return kMathAccent;
        case EmbeddedDocFamily::BASE: return kBaseAccent;
    }
    return kWriterAccent;
}

// Samples a text string at document-space twip coordinates (docX, docY).
// Supports ASCII glyphs directly and clean structured glyph blocks for non-ASCII/CJK codepoints.
bool sampleTextLine(
    const std::string& text,
    int64_t originXTwips,
    int64_t originYTwips,
    int64_t charWidthTwips,
    int64_t charHeightTwips,
    int64_t docX,
    int64_t docY) {
    if (docX < originXTwips || docY < originYTwips || docY >= originYTwips + charHeightTwips) {
        return false;
    }
    const int64_t advance = charWidthTwips + (charWidthTwips / 4);
    if (advance <= 0) return false;
    const int64_t relX = docX - originXTwips;
    const int64_t charIndex = relX / advance;
    if (charIndex < 0) return false;

    // Decode UTF-8 codepoint at charIndex
    size_t bytePos = 0;
    int64_t currentGlyph = 0;
    uint32_t codepoint = 0;
    while (bytePos < text.size()) {
        unsigned char c = static_cast<unsigned char>(text[bytePos]);
        size_t len = 1;
        uint32_t cp = c;
        if ((c & 0xE0) == 0xC0 && bytePos + 1 < text.size()) {
            len = 2;
            cp = ((c & 0x1F) << 6) | (static_cast<unsigned char>(text[bytePos + 1]) & 0x3F);
        } else if ((c & 0xF0) == 0xE0 && bytePos + 2 < text.size()) {
            len = 3;
            cp = ((c & 0x0F) << 12) |
                 ((static_cast<unsigned char>(text[bytePos + 1]) & 0x3F) << 6) |
                 (static_cast<unsigned char>(text[bytePos + 2]) & 0x3F);
        } else if ((c & 0xF8) == 0xF0 && bytePos + 3 < text.size()) {
            len = 4;
            cp = ((c & 0x07) << 18) |
                 ((static_cast<unsigned char>(text[bytePos + 1]) & 0x3F) << 12) |
                 ((static_cast<unsigned char>(text[bytePos + 2]) & 0x3F) << 6) |
                 (static_cast<unsigned char>(text[bytePos + 3]) & 0x3F);
        }
        if (currentGlyph == charIndex) {
            codepoint = cp;
            break;
        }
        bytePos += len;
        currentGlyph++;
    }
    if (currentGlyph != charIndex || codepoint == 0 || codepoint == ' ') {
        return false;
    }

    const int64_t localX = relX - (charIndex * advance);
    if (localX >= charWidthTwips) return false;

    const int32_t gx = static_cast<int32_t>((localX * 5) / std::max<int64_t>(1, charWidthTwips));
    const int32_t gy = static_cast<int32_t>(((docY - originYTwips) * 7) / std::max<int64_t>(1, charHeightTwips));
    if (gx < 0 || gx >= 5 || gy < 0 || gy >= 7) return false;

    if (codepoint >= 32 && codepoint <= 126) {
        uint8_t colBits = kFont5x7[codepoint - 32][gx];
        return ((colBits >> gy) & 1U) != 0;
    }

    // Deterministic geometric glyph representation for non-ASCII/Hangul/CJK codepoints
    // so multilingual text previews remain crisp and distinguishable across tiles.
    uint32_t hash = (codepoint * 2654435761U) ^ (codepoint >> 4);
    bool border = (gx == 0 || gx == 4 || gy == 0 || gy == 6);
    if (border) {
        return ((hash >> ((gx + gy) % 16)) & 1U) != 0 || (gy == 1 && gx >= 1 && gx <= 3);
    }
    uint32_t innerBit = (gy * 3 + gx) % 24;
    return ((hash >> innerBit) & 1U) != 0;
}

}  // namespace

void EmbeddedTileRasterizer::renderTile(
    const EmbeddedDocumentModel& doc,
    int32_t partIndex,
    uint32_t* pixelsRgba,
    int32_t pixelWidth,
    int32_t pixelHeight,
    int32_t stridePixels,
    int64_t tilePosXTwips,
    int64_t tilePosYTwips,
    int64_t tileWidthTwips,
    int64_t tileHeightTwips) {
    if (!pixelsRgba || pixelWidth <= 0 || pixelHeight <= 0 || stridePixels < pixelWidth) {
        return;
    }
    const int64_t safeTileW = std::max<int64_t>(1, tileWidthTwips);
    const int64_t safeTileH = std::max<int64_t>(1, tileHeightTwips);

    const EmbeddedPartModel* activePart = nullptr;
    if (!doc.parts.empty()) {
        int32_t clamped = std::clamp(partIndex, 0, static_cast<int32_t>(doc.parts.size()) - 1);
        activePart = &doc.parts[clamped];
    }

    const uint32_t accent = familyAccentColor(doc.family);
    const int64_t pageW = std::max<int64_t>(1440, doc.widthTwips);
    const int64_t pageH = std::max<int64_t>(1440, doc.heightTwips);

    const int64_t marginX = (doc.family == EmbeddedDocFamily::CALC) ? 0 : 1134;  // ~20mm margin
    const int64_t marginY = (doc.family == EmbeddedDocFamily::CALC) ? 0 : 1134;
    const int64_t headerHeight = (doc.family == EmbeddedDocFamily::CALC) ? 420 : 540;
    const int64_t linePitch = (doc.family == EmbeddedDocFamily::IMPRESS) ? 560 : 380;
    const int64_t charW = (doc.family == EmbeddedDocFamily::IMPRESS) ? 185 : 130;
    const int64_t charH = (doc.family == EmbeddedDocFamily::IMPRESS) ? 280 : 210;

    // Calc grid metrics (twips)
    constexpr int64_t kCalcRowHeaderW = 720;
    constexpr int64_t kCalcColW = 1680;
    constexpr int64_t kCalcRowH = 380;

    for (int32_t py = 0; py < pixelHeight; ++py) {
        uint32_t* rowPtr = pixelsRgba + (static_cast<size_t>(py) * static_cast<size_t>(stridePixels));
        const int64_t docY = tilePosYTwips + (static_cast<int64_t>(py) * safeTileH) / pixelHeight;

        for (int32_t px = 0; px < pixelWidth; ++px) {
            const int64_t docX = tilePosXTwips + (static_cast<int64_t>(px) * safeTileW) / pixelWidth;

            // Outside document canvas bounds
            if (docX < 0 || docY < 0 || docX >= pageW || docY >= pageH) {
                bool inShadow = (docX >= 90 && docX < pageW + 90 && docY >= 90 && docY < pageH + 90);
                rowPtr[px] = inShadow ? kShadowColor : kDeskBg;
                continue;
            }

            // Document outer border (15 twips ≈ 1px at 96dpi)
            if (docX < 25 || docX >= pageW - 25 || docY < 25 || docY >= pageH - 25) {
                rowPtr[px] = kPaperBorder;
                continue;
            }

            if (doc.family == EmbeddedDocFamily::CALC) {
                // Spreadsheet grid layout
                uint32_t color = kPaperWhite;
                if (docY < headerHeight || docX < kCalcRowHeaderW) {
                    color = kGridHeaderBg;
                }
                if (docY < 70) {
                    color = accent;
                } else {
                    const int64_t gridX = docX - kCalcRowHeaderW;
                    const int64_t gridY = docY - headerHeight;
                    const bool onVLine = (docX >= kCalcRowHeaderW - 18 && docX <= kCalcRowHeaderW) ||
                                         (gridX >= 0 && (gridX % kCalcColW) < 18);
                    const bool onHLine = (docY >= headerHeight - 18 && docY <= headerHeight) ||
                                         (gridY >= 0 && (gridY % kCalcRowH) < 18);
                    if (onVLine || onHLine) {
                        color = kGridLine;
                    } else if (docY >= headerHeight && docX < kCalcRowHeaderW && gridY >= 0) {
                        int64_t rowIdx = gridY / kCalcRowH;
                        std::string rowLabel = std::to_string(rowIdx + 1);
                        if (sampleTextLine(rowLabel, 140, headerHeight + rowIdx * kCalcRowH + 90, 100, 175, docX, docY)) {
                            color = kTextMuted;
                        }
                    } else if (docY >= 90 && docY < headerHeight && gridX >= 0) {
                        int64_t colIdx = gridX / kCalcColW;
                        std::string colLabel;
                        int64_t n = colIdx;
                        do {
                            colLabel.insert(colLabel.begin(), static_cast<char>('A' + (n % 26)));
                            n = (n / 26) - 1;
                        } while (n >= 0);
                        if (sampleTextLine(colLabel, kCalcRowHeaderW + colIdx * kCalcColW + 680, 140, 110, 180, docX, docY)) {
                            color = kTextMuted;
                        }
                    } else if (activePart && gridX >= 0 && gridY >= 0) {
                        int64_t rowIdx = gridY / kCalcRowH;
                        int64_t colIdx = gridX / kCalcColW;
                        if (rowIdx >= 0 && static_cast<size_t>(rowIdx) < activePart->lines.size()) {
                            const std::string& rowLine = activePart->lines[static_cast<size_t>(rowIdx)];
                            // Extract tab-separated cell text for colIdx
                            size_t start = 0;
                            int64_t curCol = 0;
                            while (curCol < colIdx && start < rowLine.size()) {
                                size_t nextTab = rowLine.find('\t', start);
                                if (nextTab == std::string::npos) {
                                    start = rowLine.size();
                                    break;
                                }
                                start = nextTab + 1;
                                curCol++;
                            }
                            if (curCol == colIdx && start < rowLine.size()) {
                                size_t end = rowLine.find('\t', start);
                                std::string cell = rowLine.substr(
                                    start,
                                    end == std::string::npos ? std::string::npos : end - start);
                                if (sampleTextLine(
                                        cell,
                                        kCalcRowHeaderW + colIdx * kCalcColW + 90,
                                        headerHeight + rowIdx * kCalcRowH + 90,
                                        95,
                                        175,
                                        docX,
                                        docY)) {
                                    color = kTextPrimary;
                                }
                            }
                        }
                    }
                }
                rowPtr[px] = color;
                continue;
            }

            // Writer / Impress / Draw / Math / Base page layout
            uint32_t color = kPaperWhite;
            if (docY < 130) {
                color = accent;
            } else if (docY >= marginY - 260 && docY < marginY - 230 &&
                       docX >= marginX && docX <= pageW - marginX) {
                color = kGridLine;
            } else if (docY >= 280 && docY < 280 + 280 && docX >= marginX) {
                std::string header = doc.title;
                if (activePart && !activePart->name.empty()) {
                    header += "  |  " + activePart->name;
                }
                if (sampleTextLine(header, marginX, 320, 145, 225, docX, docY)) {
                    color = accent;
                }
            } else if (activePart && docY >= marginY && docX >= marginX && docX < pageW - marginX) {
                const int64_t relY = docY - marginY;
                const int64_t lineIdx = relY / linePitch;
                if (lineIdx >= 0 && static_cast<size_t>(lineIdx) < activePart->lines.size()) {
                    const std::string& lineText = activePart->lines[static_cast<size_t>(lineIdx)];
                    const int64_t lineOriginY = marginY + (lineIdx * linePitch) + 40;
                    if (sampleTextLine(lineText, marginX, lineOriginY, charW, charH, docX, docY)) {
                        color = (lineIdx == 0) ? accent : kTextPrimary;
                    }
                }
            }
            rowPtr[px] = color;
        }
    }
}

}  // namespace libre
