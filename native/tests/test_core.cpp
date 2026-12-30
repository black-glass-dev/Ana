// test_core.cpp — host tests for the C++ core (no Android SDK required).
// Build & run (see CI "Host C++ tests" step):
//   g++ -std=c++17 -O2 -I app/src/main/cpp
//       app/src/main/cpp/core/params_core.cpp
//       app/src/main/cpp/core/cpu_filter.cpp
//       native/tests/test_core.cpp -o /tmp/test_core && /tmp/test_core
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

#include "core/cpu_filter.h"
#include "core/params_core.h"

using namespace unanamorphic;

static int failures = 0;
static int checks = 0;

#define CHECK(cond, msg)                                        \
    do {                                                        \
        ++checks;                                               \
        if (!(cond)) {                                          \
            ++failures;                                         \
            std::printf("FAIL: %s (%s:%d)\n", msg, __FILE__, __LINE__); \
        }                                                       \
    } while (0)

static bool near(float a, float b, float eps = 0.01f) { return std::abs(a - b) <= eps; }

int main() {
    // --- displayAspect maths (the de-squeeze table from docs/RESEARCH.md) ---
    CHECK(near(displayAspect(1920, 1080, 1.33f, 0, 0), 2.37f, 0.02f), "16:9 x1.33 ~= 2.37");
    CHECK(near(displayAspect(1440, 1080, 2.0f, 0, 0), 2.6667f, 0.01f), "4:3 x2.0 ~= 2.67");
    CHECK(near(displayAspect(1920, 1080, 2.0f, 1, 0), 0.8889f, 0.01f), "squeeze mode divides");
    CHECK(near(displayAspect(1920, 1080, 1.5f, 0, 2.39f), 2.39f), "target aspect wins");
    CHECK(near(displayAspect(0, 0, 1.5f, 0, 0), 16.0f / 9.0f), "bad input -> 16:9");

    // --- computeOutputSize: height preserved, width follows aspect ---
    {
        const auto s = computeOutputSize({1920, 1080, 1.33f, 0, 0.0f, 0, 0});
        CHECK(s.height == 1080, "height preserved");
        CHECK(s.width % 2 == 0 && s.height % 2 == 0, "even dimensions");
        CHECK(std::abs(s.width - 2554) <= 2, "1920x1080 @1.33 -> ~2554 wide");
    }
    {
        const auto s = computeOutputSize({1440, 1080, 2.0f, 0, 0.0f, 0, 0});
        CHECK(s.width == 2880 && s.height == 1080, "4:3 x2 -> 2880x1080");
    }
    {
        // Target scope crop on 16:9 with 1.5x: 1080 * 2.39
        const auto s = computeOutputSize({1920, 1080, 1.5f, 0, 2.39f, 0, 0});
        CHECK(std::abs(s.width - 2581) <= 1, "scope target width");
    }
    {
        // Cap: 3840 wide source x2 would exceed 4096 cap -> scaled, AR kept.
        const auto s = computeOutputSize({3840, 2160, 2.0f, 0, 0.0f, 4096, 0});
        CHECK(s.width <= 4096, "maxWidth cap respected");
        CHECK(s.width % 2 == 0 && s.height % 2 == 0, "capped dims still even");
        CHECK(near(static_cast<float>(s.width) / s.height, 3.5556f, 0.01f), "cap keeps aspect");
    }
    {
        const auto s = computeOutputSize({0, 0, 1.5f, 0, 0.0f, 0, 0});
        CHECK(s.width == 16 && s.height == 16, "invalid input -> safe minimum");
    }

    // --- scaledBitrateBps ---
    CHECK(scaledBitrateBps(20'000'000, 1.0, 1.5) == 30'000'000, "bitrate x1.5");
    CHECK(scaledBitrateBps(20'000'000, 2.0, 1.0) == 40'000'000, "bitrate follows pixels");
    CHECK(scaledBitrateBps(1'000'000'000, 10.0, 10.0) <= 120'000'000, "bitrate ceiling");
    CHECK(scaledBitrateBps(0, 1.0, 1.0) >= 512'000, "bitrate floor for unknown source");

    // --- CPU filter: identity at squeeze=1 on a solid colour ---
    {
        const int W = 32, H = 16;
        std::vector<uint8_t> img(static_cast<size_t>(W) * H * 4);
        for (size_t i = 0; i + 3 < img.size(); i += 4) {
            img[i] = 200; img[i + 1] = 120; img[i + 2] = 40; img[i + 3] = 255;
        }
        CpuFilterParams p;
        p.squeeze = 1.0f;
        int32_t ow = 0, oh = 0;
        auto out = applyCpuFilter(img.data(), W, H, p, ow, oh);
        CHECK(ow == W && oh == H, "identity size at 1.0x");
        CHECK(out.size() == img.size(), "identity byte size");
        CHECK(out[0] == 200 && out[1] == 120 && out[2] == 40, "solid colour preserved");
    }
    {
        // De-squeeze widens: 32 wide @2x -> 64 wide (height kept).
        const int W = 32, H = 16;
        std::vector<uint8_t> img(static_cast<size_t>(W) * H * 4, 128);
        CpuFilterParams p;
        p.squeeze = 2.0f;
        int32_t ow = 0, oh = 0;
        auto out = applyCpuFilter(img.data(), W, H, p, ow, oh);
        CHECK(ow == 64 && oh == 16, "2x widens canvas");
        CHECK(!out.empty() && out[0] == 128, "grey preserved after resize");
    }
    {
        int32_t ow = 0, oh = 0;
        auto out = applyCpuFilter(nullptr, 0, 0, CpuFilterParams{}, ow, oh);
        CHECK(out.empty() && ow == 0 && oh == 0, "null input handled");
    }

    std::printf("%d checks, %d failures\n", checks, failures);
    return failures == 0 ? 0 : 1;
}
