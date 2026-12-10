#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>

namespace uv::render {

// The frames one decoder keeps decoded around its target, behind and ahead.
struct DecodeWindow {
    int32_t behind = 0;
    int32_t ahead = 0;
    bool operator==(const DecodeWindow&) const = default;
};

/**
 * The window of one open decoder, from the frame cache's budget. Only the decoders the scene draws share the budget: a
 * decoder left open for a clip that is not on screen is parked (it decodes nothing) and gets no window. Counting the parked
 * ones shrank the windows of the layers that play (two 4K layers kept two frames ahead each with four decoders open), and
 * their frames, outside every window, were evicted first and decoded again from the key frame, over and over (SPECS 5.3).
 * Playing backwards, the window is mirrored: the frames that matter are below the target.
 */
inline DecodeWindow decodeWindow(size_t budgetBytes, size_t activeCount, size_t frameBytes, bool active, bool reverse,
                                 int32_t maxBehind, int32_t maxAhead) {
    if (!active) return {};
    const size_t share = budgetBytes / std::max<size_t>(activeCount, 1);
    const int64_t capacity = static_cast<int64_t>(share / std::max<size_t>(frameBytes, 1));
    const auto ahead = static_cast<int32_t>(std::clamp<int64_t>(capacity * 2 / 3, 1, maxAhead));
    const auto behind = static_cast<int32_t>(std::clamp<int64_t>(capacity / 4, 0, maxBehind));
    return reverse ? DecodeWindow{ahead, behind} : DecodeWindow{behind, ahead};
}

}  // namespace uv::render
