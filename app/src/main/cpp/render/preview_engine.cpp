#include "render/preview_engine.h"

#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <future>
#include <set>
#include <unordered_set>
#include <vector>

#include "decode/frame_choice.h"
#include "decode/log.h"
#include "render/decode_budget.h"
#include "render/empty_scene.h"
#include "render/layout_math.h"
#include "stabilise/stab_registry.h"

namespace uv::render {

using decode::AssetInfo;
using decode::Error;
using decode::GpuFrame;
using decode::Result;
using decode::Status;
using decode::IVideoDecoder;
using Clock = std::chrono::steady_clock;

namespace {

constexpr int32_t kDefaultLookBehind = 30;
constexpr int32_t kDefaultLookAhead = 60;
constexpr size_t kPoolSize = 6;
// Ticks fire this long before a frame is due so it is drawn and queued before the vsync that shows it.
constexpr auto kPresentLead = std::chrono::milliseconds(4);

}  // namespace

// ---------------------------------------------------------------- RenderThread

RenderThread::RenderThread() : thread_([this] { run(); }) {}

RenderThread::~RenderThread() {
    {
        std::lock_guard<std::mutex> lock(mu_);
        stop_ = true;
    }
    cv_.notify_all();
    if (thread_.joinable()) thread_.join();
}

void RenderThread::post(Task task) { postAt(std::move(task), Clock::now()); }

void RenderThread::postAt(Task task, Clock::time_point when) {
    {
        std::lock_guard<std::mutex> lock(mu_);
        tasks_.emplace(when, std::move(task));
    }
    cv_.notify_all();
}

void RenderThread::postAndWait(Task task) {
    auto done = std::make_shared<std::promise<void>>();
    std::future<void> future = done->get_future();
    post([task = std::move(task), done] {
        task();
        done->set_value();
    });
    future.wait();
}

void RenderThread::run() {
    for (;;) {
        Task task;
        {
            std::unique_lock<std::mutex> lock(mu_);
            for (;;) {
                if (stop_) return;
                if (tasks_.empty()) {
                    cv_.wait(lock);
                    continue;
                }
                const auto when = tasks_.begin()->first;
                if (when <= Clock::now()) break;
                cv_.wait_until(lock, when);
            }
            task = std::move(tasks_.begin()->second);
            tasks_.erase(tasks_.begin());
        }
        task();
    }
}

// ---------------------------------------------------------------- PreviewEngine

PreviewEngine::PreviewEngine(size_t cacheBudgetBytes, ErrorSink sink)
    : sink_(std::move(sink)), cache_(cacheBudgetBytes), thread_(std::make_unique<RenderThread>()) {}

Result<std::unique_ptr<PreviewEngine>> PreviewEngine::create(size_t cacheBudgetBytes, ErrorSink sink) {
    std::unique_ptr<PreviewEngine> engine(new PreviewEngine(cacheBudgetBytes, std::move(sink)));
    Error error{Status::Ok, ""};
    engine->thread_->postAndWait([&engine, &error] {
        engine->egl_ = std::make_unique<EglContext>();
        Error e{Status::Ok, ""};
        if (engine->egl_->init(&e, false, /*tenBit=*/true) != Status::Ok) {
            error = e;
            return;
        }
        engine->pipeline_ = std::make_unique<GlPipeline>(*engine->egl_);
        if (engine->pipeline_->init(&e) != Status::Ok) error = e;
    });
    if (error.code != Status::Ok) return error;
    return engine;
}

PreviewEngine::~PreviewEngine() {
    std::map<uint32_t, Asset> assets;
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        assets.swap(assets_);
    }
    // Decoders stop first while the render thread is still alive to drain their image readers.
    for (auto& entry : assets) entry.second.decoder->shutdown();
    assets.clear();
    thread_->postAndWait([this] {
        playing_ = false;
        cache_.clear();
        scopeActive_ = false;
        scope_.reset();
        egl_->detachScopeWindow();
        pipeline_.reset();
        egl_.reset();
    });
    thread_.reset();
}

void PreviewEngine::report(const Error& error) {
    UV_LOGE("preview error %d: %s", static_cast<int>(error.code), error.message.c_str());
    if (sink_) sink_(error);
}

Status PreviewEngine::attachSurface(ANativeWindow* window, Error* error) {
    Status result = Status::Ok;
    thread_->postAndWait([&] {
        Error e{Status::Ok, ""};
        result = egl_->attachWindow(window, &e, requestedSpace_ == OutputSpace::Hlg2020);
        if (result == Status::Ok) result = egl_->makeCurrentWindow(&e);
        if (result != Status::Ok && error != nullptr) *error = e;
        if (result == Status::Ok) {
            applyOutputSpace();
            pipeline_->clear(egl_->windowWidth(), egl_->windowHeight());
            egl_->swap(&e);
            maybeDraw(true);
        }
    });
    return result;
}

void PreviewEngine::detachSurface() {
    thread_->postAndWait([this] { egl_->detachWindow(); });
}

Status PreviewEngine::attachScopeSurface(ANativeWindow* window, Error* error) {
    Status result = Status::Ok;
    thread_->postAndWait([&] {
        Error e{Status::Ok, ""};
        result = egl_->attachScopeWindow(window, &e);
        if (result == Status::Ok) result = egl_->makeCurrentScope(&e);
        if (result == Status::Ok && !scope_) {
            auto renderer = std::make_unique<ScopeRenderer>();
            result = renderer->init(&e);
            if (result == Status::Ok) scope_ = std::move(renderer);
        }
        if (egl_->hasWindow()) egl_->makeCurrentWindow(nullptr);
        if (result != Status::Ok) {
            egl_->detachScopeWindow();
            if (egl_->hasWindow()) egl_->makeCurrentWindow(nullptr);
            if (error != nullptr) *error = e;
            return;
        }
        scopeActive_ = true;
        scopeLast_ = Clock::time_point{};
        // The scope needs a captured frame: draw the preview again, which captures and then draws the scope.
        if (egl_->hasWindow()) maybeDraw(true);
    });
    return result;
}

void PreviewEngine::detachScopeSurface() {
    thread_->postAndWait([this] {
        scopeActive_ = false;
        egl_->detachScopeWindow();
        if (egl_->hasWindow()) egl_->makeCurrentWindow(nullptr);
    });
}

void PreviewEngine::scopeSurfaceChanged() {
    const auto now = Clock::now();
    thread_->postAt([this] { renderScope(true); }, now);
    thread_->postAt([this] { renderScope(true); }, now + std::chrono::milliseconds(60));
}

void PreviewEngine::setScopeMode(int mode) {
    if (mode < 0 || mode > static_cast<int>(scope::Mode::Histogram)) return;
    thread_->post([this, mode] {
        scopeMode_ = static_cast<scope::Mode>(mode);
        renderScope(true);
    });
}

void PreviewEngine::renderScope(bool force) {
    if (!scopeActive_ || !scope_ || !egl_->hasScopeWindow() || !scope_->hasFrame()) return;
    const auto now = Clock::now();
    constexpr auto kMinInterval = std::chrono::milliseconds(33);
    if (!force && scopeLast_.time_since_epoch().count() != 0 && now - scopeLast_ < kMinInterval) {
        // Too soon after the last scope: draw once more when the interval is over so it never goes stale.
        if (!scopeTaskPending_) {
            scopeTaskPending_ = true;
            thread_->postAt([this] {
                scopeTaskPending_ = false;
                renderScope(true);
            }, scopeLast_ + kMinInterval);
        }
        return;
    }
    Error e{Status::Ok, ""};
    if (egl_->makeCurrentScope(&e) != Status::Ok) {
        UV_LOGE("scopes: %s", e.message.c_str());
        return;
    }
    scope_->render(scopeMode_, egl_->scopeWidth(), egl_->scopeHeight());
    if (egl_->swapScope(&e) != Status::Ok) UV_LOGE("scopes: %s", e.message.c_str());
    if (egl_->hasWindow()) egl_->makeCurrentWindow(nullptr);
    scopeLast_ = now;
}

void PreviewEngine::surfaceChanged() {
    // The window surface adopts its new size at the next swap and a layout pass can resize it
    // several times, so redraw now and again shortly after; maybeDraw() also redraws by itself
    // whenever a swap changed the surface size.
    const auto redraw = [this] {
        if (egl_->hasWindow()) maybeDraw(true);
    };
    const auto now = Clock::now();
    thread_->postAt(redraw, now);
    thread_->postAt(redraw, now + std::chrono::milliseconds(40));
    thread_->postAt(redraw, now + std::chrono::milliseconds(120));
}

std::shared_ptr<IVideoDecoder> PreviewEngine::decoderFor(uint32_t assetId) {
    std::lock_guard<std::mutex> lock(assetMu_);
    auto it = assets_.find(assetId);
    return it == assets_.end() ? nullptr : it->second.decoder;
}

Result<AssetInfo> PreviewEngine::openAsset(uint32_t assetId, int fd, decode::Rational fpsOverride) {
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        if (assets_.count(assetId) != 0) {
            close(fd);
            return Error{Status::InvalidState, "asset " + std::to_string(assetId) + " is already open"};
        }
    }
    decode::DecoderCallbacks callbacks;
    callbacks.onImageAvailable = [this, assetId] { thread_->post([this, assetId] { drain(assetId); }); };
    callbacks.isCached = [this, assetId](int64_t frame) { return cache_.contains(FrameKey{assetId, frame}); };
    callbacks.onError = [this, assetId](const Error& e) {
        Error tagged = e;
        tagged.asset = static_cast<int64_t>(assetId);
        report(tagged);
    };

    auto opened = decode::openVideoDecoder(fd, fpsOverride, std::move(callbacks));
    if (!opened.ok()) return opened.error();
    std::shared_ptr<IVideoDecoder> decoder(std::move(opened.value()));
    const AssetInfo info = decoder->info();
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        const SourceTransfer transfer = sourceTransferFromMedia(info.colorTransfer);
        const OutputSpace space = static_cast<OutputSpace>(effectiveSpace_.load());
        Asset asset{decoder, colorModeFor(transfer, space), quarterTurns(info.rotationDegrees)};
        asset.transfer = transfer;
        assets_[assetId] = std::move(asset);
    }
    applyWindowForBudget();
    return info;
}

void PreviewEngine::closeAsset(uint32_t assetId) {
    std::shared_ptr<IVideoDecoder> decoder;
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        auto it = assets_.find(assetId);
        if (it == assets_.end()) return;
        decoder = it->second.decoder;
        assets_.erase(it);
    }
    decoder->shutdown();  // render thread keeps draining until the codec is quiet
    thread_->post([this, assetId] {
        cache_.eraseIf([assetId](const FrameKey& k) { return k.asset == assetId; });
        if (pipeline_) pipeline_->clearSourceCache();  // the reader's buffers are gone with the decoder
        const auto gone = std::remove_if(scene_.begin(), scene_.end(), [assetId](const SceneLayer& l) { return l.title == 0 && l.asset == assetId; });
        if (gone != scene_.end()) {
            scene_.erase(gone, scene_.end());
            drawnValid_ = false;
            if (scene_.empty()) playing_ = false;
        }
    });
}

void PreviewEngine::applyWindowForBudget() {
    // The windows must fit the cache or the decoders would evict what they just produced and loop. The decoders the scene
    // draws share the budget equally; parked ones get none (see decodeWindow).
    struct Entry {
        std::shared_ptr<IVideoDecoder> decoder;
        bool active;
        bool reverse;
        uint32_t id;
    };
    std::vector<Entry> decoders;
    size_t activeCount = 0;
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        for (auto& [id, asset] : assets_) {
            decoders.push_back({asset.decoder, asset.active, asset.reverse, id});
            if (asset.active) ++activeCount;
        }
    }
    for (const Entry& e : decoders) {
        const size_t frameBytes = static_cast<size_t>(e.decoder->info().width) * e.decoder->info().height * 4;
        const DecodeWindow w =
            decodeWindow(cache_.budgetBytes(), activeCount, frameBytes, e.active, e.reverse, kDefaultLookBehind, kDefaultLookAhead);
        {
            std::lock_guard<std::mutex> lock(assetMu_);
            auto it = assets_.find(e.id);
            if (it != assets_.end()) {
                it->second.windowBehind = w.behind;
                it->second.windowAhead = w.ahead;
            }
        }
        e.decoder->setWindow(w.behind, w.ahead);
    }
}

void PreviewEngine::uploadTitle(uint32_t key, int width, int height, std::vector<uint8_t> rgba, int displayWidth,
                                int displayHeight) {
    thread_->post([this, key, width, height, displayWidth, displayHeight, rgba = std::move(rgba)] {
        Error error{Status::Ok, ""};
        if (pipeline_->uploadTitle(key, width, height, rgba.data(), &error, displayWidth, displayHeight) != Status::Ok) {
            report(error);
            return;
        }
        drawnValid_ = false;  // a changed texture under a drawn key must show up
    });
}

void PreviewEngine::uploadLut(uint32_t key, int size, std::vector<float> rgb) {
    thread_->post([this, key, size, rgb = std::move(rgb)] {
        Error error{Status::Ok, ""};
        if (pipeline_->uploadLut(key, size, rgb.data(), &error) != Status::Ok) {
            report(error);
            return;
        }
        drawnValid_ = false;  // a changed LUT under a drawn key must show up
    });
}

void PreviewEngine::releaseLut(uint32_t key) {
    thread_->post([this, key] {
        if (pipeline_) pipeline_->releaseLut(key);
    });
}

void PreviewEngine::releaseTitle(uint32_t key) {
    thread_->post([this, key] {
        if (pipeline_) pipeline_->releaseTitle(key);
    });
}

// Render thread, window (if any) current. Settles what the surface really is and re-derives the
// layer modes from it.
void PreviewEngine::applyOutputSpace() {
    const bool hdr = requestedSpace_ == OutputSpace::Hlg2020 && egl_->hasWindow() && egl_->hdrSurface();
    const OutputSpace space = hdr ? OutputSpace::Hlg2020 : OutputSpace::Sdr709;
    if (requestedSpace_ == OutputSpace::Hlg2020 && !hdr && egl_->hasWindow()) {
        UV_LOGE("HLG preview refused (ten-bit surface: %d); rendering SDR", egl_->tenBit() ? 1 : 0);
    }
    effectiveSpace_.store(static_cast<int>(space));
    pipeline_->setOutputSpace(space);
    std::lock_guard<std::mutex> lock(assetMu_);
    for (auto& entry : assets_) entry.second.mode = colorModeFor(entry.second.transfer, space);
}

OutputSpace PreviewEngine::setOutputSpace(OutputSpace requested) {
    thread_->postAndWait([&] {
        requestedSpace_ = requested;
        Error e{Status::Ok, ""};
        if (egl_->hasWindow()) {
            if (egl_->reattachWindow(&e, requested == OutputSpace::Hlg2020) != Status::Ok ||
                egl_->makeCurrentWindow(&e) != Status::Ok) {
                report(e);
                return;
            }
            pipeline_->clear(egl_->windowWidth(), egl_->windowHeight());
        }
        applyOutputSpace();
        maybeDraw(true);
    });
    return static_cast<OutputSpace>(effectiveSpace_.load());
}

void PreviewEngine::setCacheBudget(size_t bytes) {
    cache_.setBudget(bytes);  // the cache is internally synchronised; evicted frames drop here
    applyWindowForBudget();
}

void PreviewEngine::setColorMode(uint32_t assetId, ColorMode mode) {
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        auto it = assets_.find(assetId);
        if (it == assets_.end()) return;
        it->second.transfer = sourceTransferOf(mode);
        it->second.mode = colorModeFor(it->second.transfer, static_cast<OutputSpace>(effectiveSpace_.load()));
    }
    thread_->post([this] { maybeDraw(true); });
}

bool PreviewEngine::applyScene(int canvasW, int canvasH, std::vector<SceneLayer> layers) {
    std::vector<SceneLayer> kept;
    kept.reserve(layers.size());
    bool windowsChanged = false;
    // A decoder whose clip is not in the scene is parked: it keeps what it has but decodes nothing. Left running it chased
    // the last frame its clip showed, which the playing layers kept evicting, and decoded its GOP again every 250 ms: with
    // two 4K layers playing, three such decoders took most of the hardware decoder and the preview stalled for seconds.
    {
        std::unordered_set<uint32_t> drawn;
        for (const SceneLayer& layer : layers) {
            if (layer.title == 0) drawn.insert(layer.asset);
        }
        std::lock_guard<std::mutex> lock(assetMu_);
        for (auto& [id, asset] : assets_) {
            const bool active = drawn.count(id) != 0;
            if (asset.active == active) continue;
            asset.active = active;
            asset.decoder->setParked(!active);
            windowsChanged = true;
        }
    }
    for (SceneLayer& layer : layers) {
        if (layer.title != 0) {  // a rasterised title needs no decoder
            layer.transform.opacity = clampOpacity(layer.transform.opacity);
            kept.push_back(layer);
            continue;
        }
        auto decoder = decoderFor(layer.asset);
        if (!decoder) {
            report(Error{Status::NotFound, "asset " + std::to_string(layer.asset) + " is not open"});
            continue;
        }
        const int64_t last = std::max<int64_t>(decoder->info().durationFrames - 1, 0);
        layer.frame = std::clamp<int64_t>(layer.frame, 0, last);
        layer.transform.opacity = clampOpacity(layer.transform.opacity);
        {
            std::lock_guard<std::mutex> lock(assetMu_);
            auto it = assets_.find(layer.asset);
            if (it != assets_.end() && it->second.reverse != (layer.direction < 0)) {
                it->second.reverse = layer.direction < 0;
                windowsChanged = true;
            }
        }
        decoder->setTarget(layer.frame);
        kept.push_back(layer);
    }
    if (windowsChanged) applyWindowForBudget();
    scene_ = std::move(kept);
    canvasW_ = canvasW;
    canvasH_ = canvasH;
    return !scene_.empty();
}

void PreviewEngine::playScene(int canvasW, int canvasH, std::vector<SceneLayer> layers, decode::Rational fps) {
    thread_->post([this, canvasW, canvasH, fps, layers = std::move(layers)]() mutable {
        if (fps.num <= 0 || fps.den <= 0) {
            report(Error{Status::InvalidArgument, "playScene needs a positive frame rate"});
            return;
        }
        if (!applyScene(canvasW, canvasH, std::move(layers))) {
            playing_ = false;
            sceneMode_ = false;
            ++playGeneration_;
            return;
        }
        for (SceneLayer& layer : scene_) layer.baseFrame = layer.frame;
        sceneFps_ = fps;
        sceneMode_ = true;
        playing_ = true;
        playStart_ = Clock::now();
        ++playGeneration_;
        tickScene(playGeneration_);
    });
}

void PreviewEngine::tickScene(uint64_t generation) {
    if (!playing_ || !sceneMode_ || generation != playGeneration_) return;
    const int64_t elapsedNs =
        std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() + kPresentLead - playStart_).count();
    const int64_t advanced = static_cast<int64_t>(static_cast<__int128>(elapsedNs) * sceneFps_.num /
                                                  (static_cast<__int128>(sceneFps_.den) * 1000000000));
    for (SceneLayer& layer : scene_) {
        if (layer.title != 0) continue;  // a title is a still: nothing to advance
        auto decoder = decoderFor(layer.asset);
        if (!decoder) continue;
        const int64_t last = std::min<int64_t>(std::max<int64_t>(decoder->info().durationFrames - 1, 0), layer.limitFrame - 1);
        const int64_t frame = std::clamp<int64_t>(layer.baseFrame + layer.direction * advanced, 0, std::max<int64_t>(last, 0));
        if (frame != layer.frame) {
            layer.frame = frame;
            decoder->setTarget(frame);
        }
    }
    const auto frameDueNs = [&](int64_t frames) {
        return static_cast<int64_t>(static_cast<__int128>(frames) * sceneFps_.den * 1000000000 / sceneFps_.num);
    };
    const auto due = playStart_ + std::chrono::nanoseconds(frameDueNs(advanced));
    maybeDraw(false, std::chrono::duration_cast<std::chrono::nanoseconds>(due.time_since_epoch()).count());
    thread_->postAt([this, generation] { tickScene(generation); },
                    playStart_ + std::chrono::nanoseconds(frameDueNs(advanced + 1)) - kPresentLead);
}

void PreviewEngine::setScene(int canvasW, int canvasH, std::vector<SceneLayer> layers) {
    thread_->post([this, canvasW, canvasH, layers = std::move(layers)]() mutable {
        playing_ = false;
        sceneMode_ = false;
        ++playGeneration_;
        if (!applyScene(canvasW, canvasH, std::move(layers)) && emptySceneAction(false) == EmptySceneAction::Clear) {
            clearToBlack();
            return;
        }
        maybeDraw(false);
    });
}

void PreviewEngine::clearToBlack() {
    if (!egl_ || !egl_->hasWindow() || !pipeline_) return;
    Error e{Status::Ok, ""};
    pipeline_->clear(egl_->windowWidth(), egl_->windowHeight());
    if (egl_->swap(&e) != Status::Ok) report(e);
    drawnValid_ = false;  // the next scene with clips is drawn even if it matches what was on screen before
}

void PreviewEngine::seek(uint32_t assetId, int64_t frame) {
    thread_->post([this, assetId, frame] {
        applyScene(0, 0, {SceneLayer{assetId, frame, LayerTransform{}}});
        if (playing_ && !scene_.empty()) {  // keep playing from the new position
            playStart_ = Clock::now();
            playStartFrame_ = scene_[0].frame;
        }
        maybeDraw(false);
    });
}

void PreviewEngine::play(uint32_t assetId, int64_t startFrame) {
    thread_->post([this, assetId, startFrame] {
        if (!applyScene(0, 0, {SceneLayer{assetId, startFrame, LayerTransform{}}})) return;
        sceneMode_ = false;
        playing_ = true;
        playStart_ = Clock::now();
        playStartFrame_ = scene_[0].frame;
        ++playGeneration_;
        tick(playGeneration_);
    });
}

void PreviewEngine::pause() {
    thread_->post([this] {
        playing_ = false;
        sceneMode_ = false;
        ++playGeneration_;
    });
}

void PreviewEngine::tick(uint64_t generation) {
    if (!playing_ || generation != playGeneration_) return;
    // Native playback drives a single layer (see play()).
    auto decoder = scene_.empty() ? nullptr : decoderFor(scene_[0].asset);
    if (!decoder) {
        playing_ = false;
        return;
    }
    const decode::Rational fps = decoder->info().fps;
    const int64_t elapsedNs =
        std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() + kPresentLead - playStart_).count();
    const int64_t advanced = static_cast<int64_t>(static_cast<__int128>(elapsedNs) * fps.num /
                                                  (static_cast<__int128>(fps.den) * 1000000000));
    const int64_t last = std::max<int64_t>(decoder->info().durationFrames - 1, 0);
    int64_t frame = playStartFrame_ + advanced;
    if (frame >= last) {
        frame = last;
        playing_ = false;
    }
    if (frame != scene_[0].frame) {
        scene_[0].frame = frame;
        decoder->setTarget(frame);
    }
    const auto frameDueNs = [&](int64_t framesFromStart) {
        return static_cast<int64_t>(static_cast<__int128>(framesFromStart) * fps.den * 1000000000 / fps.num);
    };
    const auto due = playStart_ + std::chrono::nanoseconds(frameDueNs(frame - playStartFrame_));
    maybeDraw(false, std::chrono::duration_cast<std::chrono::nanoseconds>(due.time_since_epoch()).count());
    if (playing_) {
        thread_->postAt([this, generation] { tick(generation); },
                        playStart_ + std::chrono::nanoseconds(frameDueNs(advanced + 1)) - kPresentLead);
    }
}

void PreviewEngine::drain(uint32_t assetId) {
    auto decoder = decoderFor(assetId);
    if (!decoder) return;
    const AssetInfo info = decoder->info();
    decoder->drainImages([&](int64_t frame, AHardwareBuffer* buffer) -> int {
        int releaseFence = -1;
        const FrameKey key{assetId, frame};
        if (!cache_.contains(key)) {
            std::shared_ptr<GpuFrame> gpuFrame;
            for (auto it = pool_.begin(); it != pool_.end(); ++it) {
                if ((*it)->width() == static_cast<uint32_t>(info.width) &&
                    (*it)->height() == static_cast<uint32_t>(info.height)) {
                    gpuFrame = std::move(*it);
                    pool_.erase(it);
                    break;
                }
            }
            if (!gpuFrame) {
                auto allocated = decode::allocateGpuFrame(static_cast<uint32_t>(info.width),
                                                          static_cast<uint32_t>(info.height));
                if (!allocated.ok()) {
                    report(allocated.error());
                    decoder->markResolved(frame);
                    return -1;
                }
                gpuFrame = allocated.value();
            }
            Error error{Status::Ok, ""};
            const auto blitStart = Clock::now();
            const Status blitStatus = pipeline_->blitToFrame(buffer, *gpuFrame, &releaseFence, &error);
            times_.blitNs += std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - blitStart).count();
            ++times_.blits;
            if (blitStatus != Status::Ok) {
                report(error);
                decoder->markResolved(frame);
                return -1;
            }
            const size_t bytes = gpuFrame->bytes();
            // Evict outside every layer's playback window first; see LruCache::put.
            struct Window {
                uint32_t asset;
                int64_t lo;
                int64_t hi;
            };
            std::vector<Window> windows;
            {
                std::lock_guard<std::mutex> lock(assetMu_);
                for (const SceneLayer& layer : scene_) {
                    auto it = assets_.find(layer.asset);
                    if (it == assets_.end()) continue;
                    windows.push_back({layer.asset, layer.frame - it->second.windowBehind, layer.frame + it->second.windowAhead});
                }
            }
            const auto inWindow = [&windows](const FrameKey& k) {
                return std::any_of(windows.begin(), windows.end(),
                                   [&k](const Window& w) { return k.asset == w.asset && k.frame >= w.lo && k.frame <= w.hi; });
            };
            for (auto& old : cache_.put(key, std::move(gpuFrame), bytes, inWindow)) {
                if (old.use_count() == 1 && pool_.size() < kPoolSize) pool_.push_back(std::move(old));
            }
        }
        decoder->markResolved(frame);
        return releaseFence;
    });
    maybeDraw(false);
}

void PreviewEngine::maybeDraw(bool force, int64_t presentNs) {
    if (!egl_ || !egl_->hasWindow() || scene_.empty()) return;

    // Every layer needs a picture before anything is drawn: its exact frame, or a nearby one while that is late or
    // missing from the stream. The frames are held by shared_ptr, so they outlive the draw call.
    std::vector<std::shared_ptr<GpuFrame>> frames;
    std::vector<std::shared_ptr<GpuFrame>> extra;  // neighbouring frames of smooth slow motion and repair effects
    std::vector<LayerDraw> layers;
    std::vector<DrawnLayer> signature;
    frames.reserve(scene_.size());
    layers.reserve(scene_.size());
    signature.reserve(scene_.size());
    bool missing = false;  // a layer has no picture at all yet: keep what is on screen
    for (auto it = waits_.begin(); it != waits_.end();) {
        const bool inScene = std::any_of(scene_.begin(), scene_.end(),
                                         [&](const SceneLayer& l) { return l.title == 0 && l.asset == it->first; });
        it = inScene ? std::next(it) : waits_.erase(it);
    }
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        for (const SceneLayer& layer : scene_) {
            if (layer.title != 0) {
                LayerDraw draw;
                draw.titleKey = layer.title;
                draw.hlgPicture = layer.source == static_cast<int32_t>(SourceTransfer::Hlg);  // an HDR photo, see LayerDraw
                draw.transform = layer.transform;
                draw.fx = layer.fx;
                frames.push_back(nullptr);  // keeps `frames` and `layers` index-aligned for the canvas size below
                layers.push_back(draw);
                signature.push_back(DrawnLayer{0, 0, layer.transform, layer.title, layer.fx, layer.source});
                continue;
            }
            auto asset = assets_.find(layer.asset);
            if (asset == assets_.end()) continue;  // closed meanwhile; closeAsset() prunes the scene
            // The exact frame, or the nearest picture we have while it is late or when the stream lacks it
            // (decode/frame_choice.h); the signature records the frame shown, so the exact one redraws when it lands.
            const std::shared_ptr<decode::IVideoDecoder>& decoder = asset->second.decoder;
            std::shared_ptr<GpuFrame> frame;
            int64_t shown = layer.frame;
            bool resolved = cache_.get(FrameKey{layer.asset, layer.frame}, &frame);
            if (!resolved) {
                std::set<int64_t> cachedFrames;
                cache_.forEachKey([&](const FrameKey& k) {
                    if (k.asset == layer.asset) cachedFrames.insert(k.frame);
                });
                const decode::FrameChoice choice = decode::chooseFrame(cachedFrames, layer.frame, decoder->isUnavailable(layer.frame),
                                                                       playing_, asset->second.reverse);
                resolved = choice.kind == decode::FrameChoice::Kind::StandIn;  // nothing better will come
                if (choice.kind != decode::FrameChoice::Kind::Nothing && cache_.get(FrameKey{layer.asset, choice.frame}, &frame)) {
                    shown = choice.frame;
                    lateDraws_.fetch_add(1);
                } else {
                    frame.reset();
                }
            }
            watchLayer(layer.asset, layer.frame, resolved, decoder);
            if (!frame) {
                missing = true;
                continue;
            }
            frames.push_back(frame);
            // A clip's colour override replaces what the file says; the mode then follows the output space.
            const ColorMode mode = layer.source >= 0 ? colorModeFor(static_cast<SourceTransfer>(layer.source),
                                                                    static_cast<OutputSpace>(effectiveSpace_.load()))
                                                     : asset->second.mode;
            LayerDraw draw{frame.get(), mode, asset->second.turns, layer.transform};
            draw.level = layer.level;
            draw.fx = layer.fx;
            stab::resolveStabilisation(&draw.fx, shown);  // the stabiliser's correction for this source frame
            // Smooth slow motion and the repair effects read neighbouring source frames when they are decoded
            // (they are optional: a missing one just means the effect works with what it has).
            uint8_t neighbours = 0;
            if (layer.mix != 0.0f) {
                std::shared_ptr<GpuFrame> other;
                if (cache_.get(FrameKey{layer.asset, shown + (layer.mix > 0.0f ? 1 : -1)}, &other)) {
                    draw.blendWith = other.get();
                    draw.blendMix = std::fabs(layer.mix);
                    neighbours |= 1;
                    extra.push_back(std::move(other));
                }
            }
            const core::NeighbourNeeds needs = core::neighbourNeeds(layer.fx);
            if (needs.prev) {
                std::shared_ptr<GpuFrame> other;
                if (cache_.get(FrameKey{layer.asset, shown - 1}, &other)) {
                    draw.prev = other.get();
                    neighbours |= 2;
                    extra.push_back(std::move(other));
                }
            }
            if (needs.next) {
                std::shared_ptr<GpuFrame> other;
                if (cache_.get(FrameKey{layer.asset, shown + 1}, &other)) {
                    draw.next = other.get();
                    neighbours |= 4;
                    extra.push_back(std::move(other));
                }
            }
            layers.push_back(std::move(draw));
            signature.push_back(DrawnLayer{layer.asset, shown, layer.transform, 0, layer.fx, layer.source, layer.mix, layer.level, neighbours});
        }
    }
    if (missing) {
        if (playing_) stalls_.fetch_add(1);
        return;
    }
    if (layers.empty()) return;
    const uint64_t stabRevision = stab::StabRegistry::instance().revision();
    if (!force && drawnValid_ && drawnCanvasW_ == canvasW_ && drawnCanvasH_ == canvasH_ && drawn_ == signature &&
        drawnStabRevision_ == stabRevision) {
        return;
    }

    // Single-asset mode has no project canvas: use the first layer's displayed size.
    int canvasW = canvasW_;
    int canvasH = canvasH_;
    if (canvasW <= 0 || canvasH <= 0) {
        displaySize(static_cast<int>(frames[0]->width()), static_cast<int>(frames[0]->height()), layers[0].turns, &canvasW, &canvasH);
    }

    Error error{Status::Ok, ""};
    const auto drawStart = Clock::now();
    const int drawW = egl_->windowWidth();
    const int drawH = egl_->windowHeight();
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    const Status drawStatus = pipeline_->drawScene(layers, canvasW, canvasH, drawW, drawH, &error);
    // The scopes read the picture back from the window's own framebuffer, so capture before the swap.
    if (drawStatus == Status::Ok && scopeActive_ && scope_) {
        const Viewport shown = letterbox(canvasW, canvasH, drawW, drawH);
        scope_->capture(shown.x, shown.y, shown.w, shown.h);
    }
    const auto swapStart = Clock::now();
    {
        // Optical-flow interpolation costs GPU time: if drawing frames that use it keeps running over the
        // frame budget, blend frames instead until there is room again.
        bool interpolating = false;
        for (const LayerDraw& l : layers) interpolating = interpolating || (l.blendWith != nullptr && l.blendMix > 0.0f);
        const double drawMs = std::chrono::duration<double, std::milli>(swapStart - drawStart).count();
        if (interpolating && pipeline_->interpolationQuality() > 0) {
            slowInterpDraws_ = drawMs > 14.0 ? slowInterpDraws_ + 1 : 0;
            if (slowInterpDraws_ >= 4) {
                pipeline_->setInterpolationQuality(0);
                slowInterpDraws_ = 0;
                fastInterpDraws_ = 0;
                UV_LOGW("smooth slow motion: draws take %.1f ms, falling back to frame blending", drawMs);
            }
        } else if (interpolating && pipeline_->interpolationQuality() == 0) {
            fastInterpDraws_ = drawMs < 5.0 ? fastInterpDraws_ + 1 : 0;
            if (fastInterpDraws_ >= 90) {
                pipeline_->setInterpolationQuality(1);
                fastInterpDraws_ = 0;
            }
        }
    }
    if (drawStatus == Status::Ok) egl_->setPresentationTime(presentNs);
    const Status swapStatus = drawStatus == Status::Ok ? egl_->swap(&error) : drawStatus;
    const auto drawEnd = Clock::now();
    times_.drawNs += std::chrono::duration_cast<std::chrono::nanoseconds>(swapStart - drawStart).count();
    times_.swapNs += std::chrono::duration_cast<std::chrono::nanoseconds>(drawEnd - swapStart).count();
    ++times_.draws;
    if (swapStatus != Status::Ok) {
        report(error);
        return;
    }
    if (playing_) logStageTimes();
    if (scopeActive_) renderScope(false);
    // Swapping dequeues the next buffer, which is where a resize shows up: draw again at that size.
    if (egl_->windowWidth() != drawW || egl_->windowHeight() != drawH) {
        thread_->post([this] {
            if (egl_->hasWindow()) maybeDraw(true);
        });
    }
    drawn_ = std::move(signature);
    drawnStabRevision_ = stabRevision;  // a re-analysed table under the same key must show up
    drawnCanvasW_ = canvasW_;
    drawnCanvasH_ = canvasH_;
    drawnValid_ = true;
    framesDrawn_.fetch_add(1);
}

namespace {
// How long a layer may go without its exact frame before its decoder is re-seeked (the export waits 3 s).
constexpr auto kPlayingRecoverAfter = std::chrono::milliseconds(1000);
constexpr auto kPausedRecoverAfter = std::chrono::milliseconds(3000);
}  // namespace

void PreviewEngine::watchLayer(uint32_t asset, int64_t wanted, bool resolved, const std::shared_ptr<decode::IVideoDecoder>& decoder) {
    if (resolved) {
        waits_.erase(asset);
        return;
    }
    const auto now = Clock::now();
    const Clock::duration after = playing_ ? Clock::duration(kPlayingRecoverAfter) : Clock::duration(kPausedRecoverAfter);
    const auto recheck = [this] {
        if (egl_ && egl_->hasWindow()) maybeDraw(false);
    };
    auto [it, inserted] = waits_.try_emplace(asset, LayerWait{now, Clock::time_point{}});
    if (inserted) {
        thread_->postAt(recheck, now + after + std::chrono::milliseconds(50));
        return;
    }
    if (now - it->second.since >= after && now - it->second.lastRecover >= after) {
        it->second.lastRecover = now;
        recovers_.fetch_add(1);
        UV_LOGW("preview watchdog: asset %u has shown no exact frame for %lld ms, re-seeking to %lld", asset,
                static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(now - it->second.since).count()),
                static_cast<long long>(wanted));
        decoder->recover(wanted);
        thread_->postAt(recheck, now + after + std::chrono::milliseconds(50));
    }
}

void PreviewEngine::logStageTimes() {
    const auto now = Clock::now();
    if (times_.lastLog.time_since_epoch().count() == 0) times_.lastLog = now;
    if (now - times_.lastLog < std::chrono::seconds(1)) return;
    const auto ms = [](int64_t ns, int64_t n) { return n > 0 ? static_cast<double>(ns) / 1e6 / static_cast<double>(n) : 0.0; };
    UV_LOGI("stage ms/frame: blit %.2f (%lld) draw %.2f swap %.2f (%lld draws) stalls %lld late %lld recovers %lld",
            ms(times_.blitNs, times_.blits), static_cast<long long>(times_.blits), ms(times_.drawNs, times_.draws),
            ms(times_.swapNs, times_.draws), static_cast<long long>(times_.draws), static_cast<long long>(stalls_.load()),
            static_cast<long long>(lateDraws_.load()), static_cast<long long>(recovers_.load()));
    times_ = StageTimes{};
    times_.lastLog = now;
}

PreviewStats PreviewEngine::stats() const {
    int64_t decoded = 0;
    {
        std::lock_guard<std::mutex> lock(assetMu_);
        for (const auto& entry : assets_) decoded += entry.second.decoder->framesDecoded();
    }
    return PreviewStats{static_cast<int64_t>(cache_.usedBytes()), static_cast<int64_t>(cache_.budgetBytes()),
                        static_cast<int64_t>(cache_.size()), framesDrawn_.load(), stalls_.load(), decoded};
}

}  // namespace uv::render
