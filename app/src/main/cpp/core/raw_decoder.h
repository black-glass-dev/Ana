// raw_decoder.h — PC-grade RAW decoding via LibRaw (16-bit RGB output).
// Real demosaic (AHD), camera white balance, sRGB output, metadata flip
// applied — the same quality class as desktop converters.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace unanamorphic {

struct RawDecodeResult {
    bool ok = false;
    std::vector<uint16_t> rgb;   // interleaved RGB, 16-bit, w*h*3
    int32_t width = 0;
    int32_t height = 0;
    std::string message;
};

// Decodes camera RAW files (DNG/CR2/CR3/NEF/ARW/ORF/RW2/RAF/...).
RawDecodeResult decodeRawFile(const char* path);

}  // namespace unanamorphic
