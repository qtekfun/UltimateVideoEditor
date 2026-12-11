#pragma once

// Which decoded picture the preview shows for one layer (docs/preview-decoding-redesign.md, section 1).
// Pure and host-tested. The preview used to draw only when every layer's exact frame was cached, so a
// frame the stream never produces (variable frame rate phone video, an open GOP after a seek, a frame
// the image reader dropped) froze every layer, or left the surface black when it happened before the
// first draw. Here a missing frame degrades to the nearest picture we have; the exact one replaces it
// when it lands, because the draw signature records the frame actually shown.

#include <cstdint>
#include <cstdlib>
#include <iterator>

namespace uv::decode {

struct FrameChoice {
    enum class Kind {
        Exact,    // the wanted frame is cached
        StandIn,  // the stream never produces the wanted frame: nearest earlier cached frame, else the nearest later
        Late,     // the wanted frame is still coming: show a nearby cached frame meanwhile
        Nothing,  // no usable picture for this layer yet
    };
    Kind kind = Kind::Nothing;
    int64_t frame = -1;  // the cached frame to draw, unless Nothing
};

// While playing, a late layer repeats its newest frame at or before the wanted one, at most this many
// frames back: enough for the gaps of variable frame rate video, small enough that a decoder that has
// really fallen behind is not hidden (the watchdog sees it instead).
constexpr int64_t kLateToleranceFrames = 4;
// While paused or scrubbing, the nearest cached frame on either side within this distance is shown
// until the exact one arrives: a nearby picture instead of a black or stale preview.
constexpr int64_t kScrubToleranceFrames = 60;

// `cached`: the frames decoded for this layer's asset, an ordered set (std::set or the keys of a std::map).
// `unavailable`: the stream is known never to produce `wanted`. `reverse`: the clip plays backwards, so the frame
// "before" a late one in playing order is the next higher frame number.
template <typename OrderedSet>
FrameChoice chooseFrame(const OrderedSet& cached, int64_t wanted, bool unavailable, bool playing, bool reverse = false) {
    if (cached.count(wanted) != 0) return {FrameChoice::Kind::Exact, wanted};
    if (cached.empty()) return {};
    const auto later = cached.upper_bound(wanted);  // first frame after `wanted` (wanted itself is not cached)
    const bool hasEarlier = later != cached.begin();
    const int64_t earlier = hasEarlier ? *std::prev(later) : -1;
    if (unavailable) {
        return {FrameChoice::Kind::StandIn, hasEarlier ? earlier : *later};
    }
    if (playing) {
        if (reverse) {
            if (later != cached.end() && *later - wanted <= kLateToleranceFrames) return {FrameChoice::Kind::Late, *later};
            return {};
        }
        if (hasEarlier && wanted - earlier <= kLateToleranceFrames) return {FrameChoice::Kind::Late, earlier};
        return {};
    }
    // Paused or scrubbing: the nearest frame on either side, the earlier one on a tie.
    int64_t best = -1;
    int64_t bestDistance = kScrubToleranceFrames + 1;
    if (hasEarlier) {
        best = earlier;
        bestDistance = wanted - earlier;
    }
    if (later != cached.end() && *later - wanted < bestDistance) {
        best = *later;
        bestDistance = *later - wanted;
    }
    if (bestDistance > kScrubToleranceFrames) return {};
    return {FrameChoice::Kind::Late, best};
}

}  // namespace uv::decode
