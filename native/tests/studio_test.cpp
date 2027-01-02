#include "core/studio_filter.h"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <vector>
using namespace unanamorphic;
int main() {
    const int W = 64, H = 48;
    std::vector<uint16_t> in(W * H * 3);
    for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
        const size_t i = (size_t(y) * W + x) * 3;
        const float fx = float(x) / W, fy = float(y) / H;
        // noisy gradient + hot spot
        uint16_t noise = (uint16_t)((x * 131 + y * 37) % 900);
        in[i+0] = (uint16_t)(fx * 60000 + noise);
        in[i+1] = (uint16_t)(fy * 50000 + noise);
        in[i+2] = (uint16_t)((1-fx) * 40000 + noise);
        if (x == W/2 && y == H/3) { in[i]=65535; in[i+1]=65535; in[i+2]=65535; }
    }
    StudioParams p;
    p.squeeze = 1.0f; p.saturation = 1.0f;
    p.denoise = 0.5f; p.flareIntensity = 0.4f; p.flareThreshold = 0.6f;
    p.grain = 0.2f; p.vignette = 0.3f; p.liftBlacks = 0.05f;
    int ow = 0, oh = 0;
    auto out = studioProcess(in.data(), W, H, p, ow, oh);
    assert(!out.empty() && ow > 0 && oh > 0);
    // determinism
    int ow2 = 0, oh2 = 0;
    auto out2 = studioProcess(in.data(), W, H, p, ow2, oh2);
    assert(out == out2);
    // no NaN-ish / no all-zero
    double sum = 0; uint16_t mx = 0;
    for (auto v : out) { sum += v; if (v > mx) mx = v; }
    assert(sum > 0 && mx > 1000 && mx <= 65535);
    // crop path: crop 50% + squeeze 1.33
    StudioParams pc = p;
    pc.squeeze = 1.33f; pc.crop[0] = 0.25f; pc.crop[1] = 0.25f; pc.crop[2] = 0.5f; pc.crop[3] = 0.5f;
    int ow3 = 0, oh3 = 0;
    auto out3 = studioProcess(in.data(), W, H, pc, ow3, oh3);
    assert(!out3.empty() && ow3 > 8 && oh3 > 8);
    // rotation 90 + flip path doesn't crash
    StudioParams pr = p; pr.rotation = 90; pr.flipH = 1;
    int ow4 = 0, oh4 = 0;
    auto out4 = studioProcess(in.data(), W, H, pr, ow4, oh4);
    assert(!out4.empty());
    printf("studio: %dx%d->%dx%d  sum=%.0f max=%u  | crop %dx%d | rot/flip %dx%d\n",
           W, H, ow, oh, sum, (unsigned)mx, ow3, oh3, ow4, oh4);
    printf("studio smoke test PASS\n");
    return 0;
}
