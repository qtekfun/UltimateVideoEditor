// Host tests for how the preview shares its frame cache between decoders (render/decode_budget.h).
#include <cstdio>

#include "render/decode_budget.h"

static int g_failures = 0;
#define CHECK(...)                                                                    \
    do {                                                                              \
        if (!(__VA_ARGS__)) {                                                         \
            std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #__VA_ARGS__); \
            ++g_failures;                                                             \
        }                                                                             \
    } while (0)

using uv::render::DecodeWindow;
using uv::render::decodeWindow;

int main() {
    constexpr size_t kMiB = size_t{1} << 20;
    constexpr size_t k4k = size_t{3840} * 2160 * 4;  // one RGBA frame of 4K, about 33 MB
    constexpr size_t kBudget = 512 * kMiB;

    // Two 4K layers playing share the whole budget: 8 frames each, so 5 ahead and 2 behind.
    CHECK(decodeWindow(kBudget, 2, k4k, true, false, 30, 60) == DecodeWindow{2, 5});
    // The defect: with two more decoders open for clips no longer on screen, counting them left 2 ahead and 1 behind.
    // Parked decoders do not count, so the playing layers keep their windows.
    CHECK(decodeWindow(kBudget, 4, k4k, true, false, 30, 60) == DecodeWindow{1, 2});
    CHECK(decodeWindow(kBudget, 2, k4k, true, false, 30, 60).ahead > decodeWindow(kBudget, 4, k4k, true, false, 30, 60).ahead);
    // A parked decoder has no window at all.
    CHECK(decodeWindow(kBudget, 2, k4k, false, false, 30, 60) == DecodeWindow{});
    // Playing backwards mirrors the window.
    CHECK(decodeWindow(kBudget, 2, k4k, true, true, 30, 60) == DecodeWindow{5, 2});
    // Small frames hit the caps; a frame bigger than the share still gets one frame ahead.
    CHECK(decodeWindow(kBudget, 1, size_t{1280} * 720 * 4, true, false, 30, 60) == DecodeWindow{30, 60});
    CHECK(decodeWindow(16 * kMiB, 1, k4k, true, false, 30, 60) == DecodeWindow{0, 1});
    // Nothing active or an unknown size do not divide by zero.
    CHECK(decodeWindow(kBudget, 0, k4k, true, false, 30, 60) == DecodeWindow{4, 10});
    CHECK(decodeWindow(kBudget, 1, 0, true, false, 30, 60) == DecodeWindow{30, 60});

    if (g_failures == 0) std::printf("decode_budget_host_tests: all passed\n");
    return g_failures == 0 ? 0 : 1;
}
