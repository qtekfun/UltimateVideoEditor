#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>

#include "core/error.h"

namespace uv::thumb {

// What the thumbnail worker decodes tiles with. On the device it is a ThumbDecoder (a hardware decoder); host tests pass a fake,
// so the worker's rules (one decoder at a time, none while the preview plays) are tested without MediaCodec.
class TileDecoder {
public:
    virtual ~TileDecoder() = default;
    // Decodes the frame at (or the first frame after) `timeUs` into one RGB565 tile of kTilePixels values.
    virtual core::Status decodeTile(int64_t timeUs, const std::atomic<bool>& cancel, uint16_t* out) = 0;
};

// Opens a decoder for the media behind `fd` (not owned); null with `status` (and optionally `detail`) set on failure.
using TileDecoderOpener = std::function<std::unique_ptr<TileDecoder>(int fd, core::Status* status, std::string* detail)>;

}  // namespace uv::thumb
