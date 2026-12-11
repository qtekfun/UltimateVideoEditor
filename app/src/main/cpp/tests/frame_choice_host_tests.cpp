// Host tests for which picture the preview shows for a layer whose exact frame is not cached (decode/frame_choice.h).
#include <cstdio>
#include <set>

#include "decode/frame_choice.h"

static int g_failures = 0;
#define CHECK(...)                                                                    \
    do {                                                                              \
        if (!(__VA_ARGS__)) {                                                         \
            std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #__VA_ARGS__); \
            ++g_failures;                                                             \
        }                                                                             \
    } while (0)

using uv::decode::chooseFrame;
using uv::decode::FrameChoice;
using Kind = FrameChoice::Kind;

static bool is(FrameChoice c, Kind kind, int64_t frame) { return c.kind == kind && c.frame == frame; }

int main() {
    const std::set<int64_t> cached{10, 11, 12, 14, 15};

    // An exact frame always wins, even one flagged as missing.
    CHECK(is(chooseFrame(cached, 12, false, true), Kind::Exact, 12));
    CHECK(is(chooseFrame(cached, 12, true, false), Kind::Exact, 12));

    // The defect (reference phone, variable frame rate phone clip): frame 13 is a gap the stream never fills. Playing waited
    // for it, froze every layer of the scene and drew black when it came first. Now the frame before stands in.
    CHECK(is(chooseFrame(cached, 13, true, true), Kind::StandIn, 12));
    CHECK(is(chooseFrame(cached, 13, false, true), Kind::Late, 12));  // even before the decoder has given up on it
    // A missing frame with nothing before it: the nearest later one (a stream whose first picture is not frame 0).
    CHECK(is(chooseFrame(cached, 3, true, true), Kind::StandIn, 10));
    // Past the end of the stream: the last frame.
    CHECK(is(chooseFrame(cached, 40, true, true), Kind::StandIn, 15));

    // Playing: a late frame repeats a recent one, but not one far behind (that is a stalled decoder, left to the watchdog).
    CHECK(is(chooseFrame(cached, 19, false, true), Kind::Late, 15));
    CHECK(chooseFrame(cached, 20, false, true).kind == Kind::Nothing);
    // Playing never shows a frame from the future for a late one.
    CHECK(chooseFrame(cached, 5, false, true).kind == Kind::Nothing);

    // Playing backwards: the frame shown before a late one is the next higher frame number.
    CHECK(is(chooseFrame(cached, 13, false, true, true), Kind::Late, 14));
    CHECK(chooseFrame(cached, 5, false, true, true).kind == Kind::Nothing);

    // Paused or scrubbing: the nearest cached frame on either side, the earlier on a tie, within the scrub tolerance.
    CHECK(is(chooseFrame(cached, 13, false, false), Kind::Late, 12));
    CHECK(is(chooseFrame(cached, 5, false, false), Kind::Late, 10));
    CHECK(is(chooseFrame(std::set<int64_t>{10, 20}, 15, false, false), Kind::Late, 10));
    CHECK(is(chooseFrame(std::set<int64_t>{10, 20}, 16, false, false), Kind::Late, 20));
    CHECK(chooseFrame(cached, 15 + uv::decode::kScrubToleranceFrames + 1, false, false).kind == Kind::Nothing);
    CHECK(is(chooseFrame(cached, 15 + uv::decode::kScrubToleranceFrames, false, false), Kind::Late, 15));

    // Nothing decoded yet: nothing to show, whatever the flags say.
    CHECK(chooseFrame(std::set<int64_t>{}, 0, true, true).kind == Kind::Nothing);
    CHECK(chooseFrame(std::set<int64_t>{}, 0, false, false).kind == Kind::Nothing);

    if (g_failures == 0) std::printf("frame_choice_host_tests: all passed\n");
    return g_failures == 0 ? 0 : 1;
}
