// raw_decoder.cpp — LibRaw wrapper. Settings chosen for max quality:
// 16-bit output, camera white balance, AHD demosaic, full resolution.
#include "raw_decoder.h"

#include <algorithm>
#include <cstring>
#include <libraw/libraw.h>

namespace unanamorphic {

RawDecodeResult decodeRawFile(const char* path) {
    RawDecodeResult res;
    if (path == nullptr || path[0] == '\0') {
        res.message = "empty path";
        return res;
    }
    try {
        LibRaw proc;
        // PC-converter quality settings.
        proc.imgdata.params.use_camera_wb = 1;      // trust the camera's WB
        proc.imgdata.params.output_bps = 16;        // true 16-bit output
        proc.imgdata.params.output_color = 1;       // sRGB
        proc.imgdata.params.gamm[0] = 1.0;          // 1/1 + 0.2 toe (LibRaw
        proc.imgdata.params.gamm[1] = 1.0;          //  default sRGB-ish curve)
        proc.imgdata.params.no_auto_bright = 1;     // don't stretch levels
        proc.imgdata.params.half_size = 0;          // full resolution
        proc.imgdata.params.user_flip = -1;         // honour metadata flip

        const int rcOpen = proc.open_file(path);
        if (rcOpen != LIBRAW_SUCCESS) {
            proc.recycle();
            res.message = std::string("open failed: ") + LibRaw::strerror(rcOpen);
            return res;
        }
        const int rcUnpack = proc.unpack();
        if (rcUnpack != LIBRAW_SUCCESS) {
            proc.recycle();
            res.message = std::string("unpack failed: ") + LibRaw::strerror(rcUnpack);
            return res;
        }
        const int rcProc = proc.dcraw_process();
        if (rcProc != LIBRAW_SUCCESS) {
            proc.recycle();
            res.message = std::string("process failed: ") + LibRaw::strerror(rcProc);
            return res;
        }

        const int w = static_cast<int>(proc.imgdata.sizes.width);
        const int h = static_cast<int>(proc.imgdata.sizes.height);
        const int colors = static_cast<int>(proc.imgdata.idata.colors);
        if (w <= 0 || h <= 0 || colors < 1) {
            proc.recycle();
            res.message = "bad dimensions";
            return res;
        }
        res.width = w;
        res.height = h;
        res.rgb.resize(static_cast<size_t>(w) * h * 3);
        ushort(*img)[4] = proc.imgdata.image;
        const size_t n = static_cast<size_t>(w) * h;
        if (colors == 3 || colors == 4) {
            for (size_t i = 0; i < n; ++i) {
                res.rgb[i * 3 + 0] = img[i][0];
                res.rgb[i * 3 + 1] = img[i][1];
                res.rgb[i * 3 + 2] = img[i][2];
            }
        } else {  // monochrome — replicate
            for (size_t i = 0; i < n; ++i) {
                const uint16_t v = img[i][0];
                res.rgb[i * 3 + 0] = v;
                res.rgb[i * 3 + 1] = v;
                res.rgb[i * 3 + 2] = v;
            }
        }
        proc.recycle();
        res.ok = true;
        return res;
    } catch (const std::exception& e) {
        res.message = std::string("exception: ") + e.what();
        return res;
    } catch (...) {
        res.message = "unknown exception";
        return res;
    }
}

}  // namespace unanamorphic
