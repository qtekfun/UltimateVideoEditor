// Deterministic host simulation of the decoder worker + a sequential (export) consumer.
//
// It mirrors the algorithm of decode/video_decoder.cpp (findMissing / needsFrame / step / pump, one frame
// released to the image reader at a time, the reader keeping only the newest undrained image) in virtual time,
// and uses the production policy functions `needsSeek` and `pendingExpiredAfterDrain` unchanged. The codec is a
// fake: a stream with a key frame every `gop` frames, `decodeMs` per output frame, `seekMs` per flush.
//
// Purpose: reproduce the long-GOP export slowdown (backward seeks and re-decodes from the key frame), keep the
// fix (one frame in flight) from regressing, and print seeks / decoded / discarded / effective fps so the numbers
// can be quoted. It is a model: the real throughput on a device also depends on the GPU draw and the encoder,
// which only `scripts/run-export-throughput.sh` measures.
//
// Build: scripts/run-native-tests.sh (also part of the CMake host tests as uv_decode_sim_host_tests).
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <deque>
#include <map>
#include <set>
#include <vector>

#include "decode/frame_rate.h"
#include "decode/pending_policy.h"
#include "decode/seek_policy.h"
#include "decode/status.h"

static int g_failures = 0;
#define CHECK(cond)                                                              \
    do {                                                                         \
        if (!(cond)) {                                                           \
            std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
            ++g_failures;                                                        \
        }                                                                        \
    } while (0)

namespace {

struct SimParams {
    int64_t frames = 600;        // frames in the stream (and consumed by the export)
    int64_t gop = 240;           // key frame every `gop` frames
    double decodeMs = 4.0;       // codec time per output frame
    double seekMs = 20.0;        // flush + restart cost
    double renderLatencyMs = 1.0;  // release -> image available in the reader
    double drawMs = 8.0;         // consumer time per frame (draw + encode)
    size_t inFlight = uv::decode::kMaxInFlightFrames;  // the production value
    bool readerKeepsNewestOnly = true;  // BufferQueue behaviour seen on the reference phone
    int32_t lookBehind = 0;
    int32_t lookAhead = 4;       // kDecodeAhead in encode/export_engine.cpp
    // A jump back in the consumer's position (interactive scrub): after `jumpAt` frames target moves to jumpTo.
    int64_t jumpAt = -1;
    int64_t jumpTo = 0;
    // Frames the stream really has, as timeline frame numbers (sorted). Empty: every frame 0..frames-1. A 30 fps clip on a
    // 60 fps timeline has the even ones; `gop` then counts stream frames.
    std::vector<int64_t> streamFrames;
    int64_t startAt = 0;   // first frame the consumer asks for
    bool markGaps = true;  // VideoDecoder::pump marking the frames between two consecutive outputs as unavailable
};

struct SimResult {
    int64_t seeks = 0;
    int64_t outputs = 0;    // frames the codec produced
    int64_t rendered = 0;   // released for rendering
    int64_t dropped = 0;    // produced and discarded without rendering
    int64_t lost = 0;       // rendered but replaced in the reader before the consumer took them
    int64_t consumed = 0;
    int64_t substituted = 0;       // timeline frames the consumer showed with an earlier picture
    int64_t wrongSubstitutes = 0;  // ... that was not the latest frame the stream has at or before it
    int64_t lateSubstitutes = 0;   // shown with a later picture, the earlier one having been recycled (two lacking frames in a row)
    std::map<int64_t, int64_t> shown;  // substituted frame -> the frame that stood in
    double elapsedMs = 0;
    bool timedOut = false;
    double fps() const { return elapsedMs > 0 ? 1000.0 * static_cast<double>(consumed) / elapsedMs : 0; }
};

constexpr int64_t kPendingTimeoutMs = 400;
constexpr int64_t kPendingHardTimeoutMs = 5000;

class Sim {
public:
    explicit Sim(const SimParams& p) : p_(p) {
        if (p_.streamFrames.empty()) {
            for (int64_t f = 0; f < p_.frames; ++f) p_.streamFrames.push_back(f);
        }
        lastFrame_ = p_.streamFrames.back();
    }

    SimResult run() {
        double tDecoder = 0, tConsumer = 0;
        int64_t next = p_.startAt;  // output frame being fetched
        bool drawing = false;       // consumer is in its draw phase
        bool jumped = false;
        int64_t consumerSource = 0;
        target_ = next;
        while (next < p_.frames && now_ < 120000.0) {
            if (tDecoder <= tConsumer) {
                now_ = std::max(now_, tDecoder);
                tDecoder = now_ + decoderStep();
            } else {
                now_ = std::max(now_, tConsumer);
                if (drawing) {  // draw finished: evict, move on
                    // export_engine evictBefore: the newest held frame stays when everything held is older (it is the stand-in).
                    for (auto it = cache_.begin(); it != cache_.end() && *it < consumerSource && std::next(it) != cache_.end();) it = cache_.erase(it);
                    ++result_.consumed;
                    ++next;
                    drawing = false;
                    if (!jumped && p_.jumpAt >= 0 && next == p_.jumpAt) {  // interactive scrub, once
                        next = p_.jumpTo;
                        jumped = true;
                    }
                    if (next >= p_.frames) break;
                    tConsumer = now_;
                    continue;
                }
                consumerSource = next;
                target_ = consumerSource;  // setTarget
                drain();
                if (cache_.count(consumerSource) == 0 && (unavailable_.count(consumerSource) != 0 || consumerSource > lastFrame_)) {
                    // export_engine fetch(): the stream never produces this frame, so the latest earlier one stands in.
                    // pickSourceFrame: the nearest earlier decoded frame, else (the frames before it were already recycled) the
                    // nearest later one.
                    auto later = cache_.upper_bound(consumerSource);
                    if (later != cache_.begin() || later != cache_.end()) {
                        const bool earlier = later != cache_.begin();
                        const int64_t shown = earlier ? *std::prev(later) : *later;
                        auto have = std::upper_bound(p_.streamFrames.begin(), p_.streamFrames.end(), consumerSource);
                        ++result_.substituted;
                        result_.shown[consumerSource] = shown;
                        if (!earlier) ++result_.lateSubstitutes;
                        if (earlier && (have == p_.streamFrames.begin() || shown != *std::prev(have))) ++result_.wrongSubstitutes;
                        drawing = true;
                        tConsumer = now_ + p_.drawMs;
                        continue;
                    }
                }
                if (cache_.count(consumerSource) != 0) {
                    drawing = true;
                    tConsumer = now_ + p_.drawMs;
                } else {
                    tConsumer = now_ + 0.2;  // woken by the next image
                    if (now_ - lastProgress_ > 3000) {  // export_engine's recover()
                        pending_.clear();
                        forceSeek_ = true;
                        lastProgress_ = now_;
                    }
                }
            }
        }
        result_.timedOut = next < p_.frames;
        result_.elapsedMs = now_;
        return result_;
    }

private:
    // ---- consumer side -------------------------------------------------------------------------------
    void drain() {
        for (auto it = reader_.begin(); it != reader_.end();) {
            if (it->arrivalMs <= now_) {
                cache_.insert(it->frame);
                pending_.erase(it->frame);
                lastProgress_ = now_;
                it = reader_.erase(it);
            } else {
                ++it;
            }
        }
        lastDrainMs_ = static_cast<int64_t>(now_);
    }

    // ---- decoder side (mirrors video_decoder.cpp) ------------------------------------------------------
    bool expired(int64_t releasedMs) const {
        return uv::decode::pendingExpiredAfterDrain(releasedMs, lastDrainMs_, static_cast<int64_t>(now_),
                                                    kPendingTimeoutMs, kPendingHardTimeoutMs);
    }

    bool needsFrame(int64_t frame) {
        if (unavailable_.count(frame) != 0) return false;
        if (cache_.count(frame) != 0) return false;
        auto it = pending_.find(frame);
        if (it == pending_.end()) return true;
        if (expired(it->second)) {
            pending_.erase(it);
            return true;
        }
        return false;
    }

    size_t inFlightCount() {
        for (auto it = pending_.begin(); it != pending_.end();) {
            it = expired(it->second) ? pending_.erase(it) : std::next(it);
        }
        return pending_.size();
    }

    bool findMissing(int64_t target, int64_t* missing) {
        const int64_t clamped = std::clamp<int64_t>(target, 0, lastFrame_);
        const int64_t lo = std::max<int64_t>(0, clamped - p_.lookBehind);
        const int64_t hi = std::min<int64_t>(lastFrame_, clamped + p_.lookAhead);
        for (int64_t f = clamped; f <= hi; ++f) {
            if (needsFrame(f)) {
                *missing = f;
                return true;
            }
        }
        for (int64_t f = clamped - 1; f >= lo; --f) {
            if (needsFrame(f)) {
                *missing = f;
                return true;
            }
        }
        if (!p_.markGaps) return false;
        // VideoDecoder::findMissing: the whole window is absent from the stream, so fetch the next real frame beyond it.
        for (int64_t f = clamped; f <= hi; ++f) {
            if (unavailable_.count(f) == 0) return false;
        }
        const int64_t reach = std::min<int64_t>(lastFrame_, hi + 8);
        for (int64_t f = hi + 1; f <= reach; ++f) {
            if (unavailable_.count(f) != 0) continue;
            if (needsFrame(f)) {
                *missing = f;
                return true;
            }
            break;
        }
        return false;
    }

    // Returns the virtual time this step took.
    double decoderStep() {
        int64_t missing = 0;
        if (!findMissing(target_, &missing)) return 0.2;  // idle until the next setTarget
        const int64_t clamped = std::clamp<int64_t>(target_, 0, lastFrame_);
        const int64_t lo = std::max<int64_t>(0, clamped - p_.lookBehind);
        const int64_t hi = std::min<int64_t>(lastFrame_, clamped + p_.lookAhead);
        double cost = 0;
        const bool forced = forceSeek_;
        forceSeek_ = false;
        if (uv::decode::needsSeek(forced, primed_, awaiting_, decodePos_, missing, seekGoal_)) {
            ++result_.seeks;
            const int64_t at = std::lower_bound(p_.streamFrames.begin(), p_.streamFrames.end(), missing) - p_.streamFrames.begin();
            cursor_ = (at / p_.gop) * p_.gop;  // index of the previous sync frame
            primed_ = true;
            awaiting_ = true;
            seekGoal_ = missing;
            cost += p_.seekMs;
        }
        // pump
        if (inFlightCount() >= p_.inFlight) return cost + 2.0;  // backpressure
        if (cursor_ >= static_cast<int64_t>(p_.streamFrames.size())) {  // end of stream
            primed_ = false;
            return cost + 1.0;
        }
        const int64_t frame = p_.streamFrames[static_cast<size_t>(cursor_++)];
        ++result_.outputs;
        cost += p_.decodeMs;
        if (seekGoal_ >= 0 && frame >= seekGoal_) {
            if (frame > seekGoal_) unavailable_.insert(seekGoal_);  // "frame N never produced"
            seekGoal_ = -1;
        }
        if (p_.markGaps && !awaiting_ && decodePos_ > 0 && frame > decodePos_ && frame - decodePos_ <= 8) {
            for (int64_t gap = decodePos_; gap < frame; ++gap) unavailable_.insert(gap);  // VideoDecoder::pump
        }
        awaiting_ = false;
        decodePos_ = frame + 1;
        bool inWindow = frame >= lo && frame <= hi;
        if (p_.markGaps && !inWindow && frame > hi && frame - hi <= 8) {  // VideoDecoder::nothingNeededBefore
            inWindow = true;
            for (int64_t f = std::clamp<int64_t>(target_, 0, lastFrame_); f < frame; ++f) {
                if (needsFrame(f)) {
                    inWindow = false;
                    break;
                }
            }
        }
        if (inWindow && needsFrame(frame)) {
            ++result_.rendered;
            pending_[frame] = static_cast<int64_t>(now_ + cost);
            if (p_.readerKeepsNewestOnly && !reader_.empty()) {
                result_.lost += static_cast<int64_t>(reader_.size());  // replaced before it was taken
                reader_.clear();
            }
            reader_.push_back({frame, now_ + cost + p_.renderLatencyMs});
        } else {
            ++result_.dropped;
        }
        return cost;
    }

    struct Image {
        int64_t frame;
        double arrivalMs;
    };

    SimParams p_;
    SimResult result_;
    double now_ = 0;
    int64_t lastFrame_ = 0;
    int64_t target_ = 0;
    // decoder
    bool primed_ = false, awaiting_ = false, forceSeek_ = false;
    int64_t decodePos_ = 0, seekGoal_ = -1, cursor_ = 0;
    std::map<int64_t, int64_t> pending_;
    std::deque<Image> reader_;
    // shared with the consumer
    std::set<int64_t> cache_;
    std::set<int64_t> unavailable_;
    int64_t lastDrainMs_ = 0;
    double lastProgress_ = 0;
};

SimResult simulate(const SimParams& p) { return Sim(p).run(); }

double idealFps(const SimParams& p) { return 1000.0 / std::max(p.decodeMs, p.drawMs); }

void report(const char* name, const SimParams& p, const SimResult& r) {
    std::printf("%-34s gop=%-4lld inflight=%zu | seeks %-4lld outputs %-5lld rendered %-5lld dropped %-5lld lost %-4lld | "
                "%7.1f fps (ideal %.1f, pure decode %.1f)%s\n",
                name, static_cast<long long>(p.gop), p.inFlight, static_cast<long long>(r.seeks),
                static_cast<long long>(r.outputs), static_cast<long long>(r.rendered),
                static_cast<long long>(r.dropped), static_cast<long long>(r.lost), r.fps(), idealFps(p),
                1000.0 / p.decodeMs, r.timedOut ? "  TIMED OUT" : "");
}

// The fix: one frame in flight. Sequential export on a stream with a single key frame performs exactly one
// seek, loses no frame, and runs within 15% of the pipelined ideal max(decode, draw).
void sequentialLongGopIsOneSeekAndNearIdeal() {
    CHECK(uv::decode::kMaxInFlightFrames == 1);  // raising it brings the slowdown back, see manyInFlight... below
    SimParams p;
    p.gop = 100000;
    const SimResult r = simulate(p);
    report("long GOP, 1 in flight (now)", p, r);
    CHECK(!r.timedOut);
    CHECK(r.consumed == p.frames);
    CHECK(r.seeks == 1);
    CHECK(r.lost == 0);
    CHECK(r.fps() >= 0.85 * idealFps(p));
}

void sequentialShortGopIsOneSeek() {
    SimParams p;
    p.gop = 30;
    const SimResult r = simulate(p);
    report("GOP 30, 1 in flight (now)", p, r);
    CHECK(r.seeks == 1);
    CHECK(r.lost == 0);
    CHECK(r.fps() >= 0.85 * idealFps(p));
}

void decodeBoundAndDrawBoundBothNearIdeal() {
    SimParams slowDecode;
    slowDecode.gop = 240;
    slowDecode.decodeMs = 12;  // 4K HEVC class
    slowDecode.drawMs = 6;
    const SimResult a = simulate(slowDecode);
    report("decode-bound (12 ms / 6 ms)", slowDecode, a);
    CHECK(a.seeks == 1);
    CHECK(a.fps() >= 0.85 * idealFps(slowDecode));

    SimParams slowDraw;
    slowDraw.gop = 240;
    slowDraw.decodeMs = 3;
    slowDraw.drawMs = 15;  // two layers + encoder
    const SimResult b = simulate(slowDraw);
    report("draw-bound (3 ms / 15 ms)", slowDraw, b);
    CHECK(b.seeks == 1);
    CHECK(b.fps() >= 0.85 * idealFps(slowDraw));
}

// The bug this pass reproduces: with several frames in flight the reader keeps only the newest, the lost frames
// are retried after the pending timeout, and each retry is a backward seek and a re-decode from the key frame.
void manyInFlightReproducesTheSlowdown() {
    SimParams good;
    good.gop = 100000;
    const SimResult fixed = simulate(good);
    SimParams bad = good;
    bad.inFlight = 4;
    const SimResult old = simulate(bad);
    report("long GOP, 4 in flight (before)", bad, old);
    CHECK(old.lost > 0);
    CHECK(old.seeks > fixed.seeks);
    CHECK(old.fps() < 0.6 * fixed.fps());
    std::printf("  -> speed-up from the fix: %.1fx (%.1f -> %.1f fps)\n", fixed.fps() / std::max(old.fps(), 1e-9), old.fps(),
                fixed.fps());
}

// Interactive behaviour must be unchanged: moving the target backwards past the decoder (a scrub) seeks once,
// then continues forwards without more seeks.
void scrubBackSeeksOnce() {
    SimParams p;
    p.gop = 240;
    p.frames = 400;
    p.jumpAt = 300;
    p.jumpTo = 100;
    const SimResult r = simulate(p);
    report("scrub back at 300 -> 100", p, r);
    CHECK(!r.timedOut);
    CHECK(r.seeks == 2);  // the initial one and the jump
}

// A target a long way ahead of the decoder (a cut to another part of the clip) seeks once.
void jumpForwardBeyondOneGopSeeksOnce() {
    SimParams p;
    p.gop = 60;
    p.frames = 600;
    p.jumpAt = 100;
    p.jumpTo = 500;
    const SimResult r = simulate(p);
    report("jump forward 100 -> 500", p, r);
    CHECK(!r.timedOut);
    CHECK(r.seeks == 2);
}

// A 30 fps clip and a 27 fps clip on a 60 fps timeline, fetched frame by frame as the exporter does (the log of the failed 4K
// export: a seek for nearly every frame the stream lacks, each one a flush and a re-decode from the key frame). The codec
// outputs in presentation order, so the B-frame reordering inside it does not change what the worker sees.
SimParams lowRateClip(int64_t rateNum, bool markGaps) {
    SimParams p;
    p.frames = 600;
    p.gop = 60;  // stream frames (about 2 s)
    p.decodeMs = 8.0;
    p.seekMs = 60.0;  // a 4K hardware flush
    p.markGaps = markGaps;
    for (int64_t i = 0; (i * 60 + rateNum / 2) / rateNum < p.frames; ++i) p.streamFrames.push_back((i * 60 + rateNum / 2) / rateNum);
    return p;
}

void lowRateClipsDoNotSeekPerMissingFrame() {
    for (const int64_t rate : {30, 27}) {
        char name[64];
        const SimResult fixed = simulate(lowRateClip(rate, true));
        std::snprintf(name, sizeof(name), "%lld fps on 60, gaps marked", static_cast<long long>(rate));
        report(name, lowRateClip(rate, true), fixed);
        CHECK(!fixed.timedOut);
        CHECK(fixed.consumed == 600);
        CHECK(fixed.seeks == 1);               // only the first one: no real jump in this run
        CHECK(fixed.substituted > 200);        // the lacking frames were shown with the previous picture ...
        CHECK(fixed.wrongSubstitutes == 0);    // ... which is the latest one the stream has
        if (rate == 30) CHECK(fixed.lateSubstitutes == 0);
        CHECK(fixed.lost == 0);

        const SimResult old = simulate(lowRateClip(rate, false));
        std::snprintf(name, sizeof(name), "%lld fps on 60, before", static_cast<long long>(rate));
        report(name, lowRateClip(rate, false), old);
        CHECK(old.seeks > 100);  // the seek-per-frame thrash this guards against
        CHECK(old.fps() < 0.5 * fixed.fps());
        CHECK(old.wrongSubstitutes == 0);
    }
}

// Real jumps still seek: a cut to another part of a 30 fps clip costs one seek, not one per missing frame afterwards.
void lowRateClipJumpSeeksOnce() {
    SimParams p = lowRateClip(30, true);
    p.jumpAt = 100;
    p.jumpTo = 480;
    const SimResult r = simulate(p);
    report("30 fps on 60, jump 100 -> 480", p, r);
    CHECK(!r.timedOut);
    CHECK(r.seeks == 2);
    CHECK(r.wrongSubstitutes == 0);
}

// The stall of the failed 4K export: a stretch of seven frames the stream cannot produce after a seek (open GOP: the pictures before a
// key frame in display order are dropped), every frame of the window known to be absent and nothing in the consumer's cache. The
// decoder used to idle and the consumer to wait for ever (the recovery found nothing missing); now the decoder fetches the next
// real frame and the consumer shows it.
SimParams holeAt(int64_t holeFrom, int64_t holeTo, int64_t startAt, bool fixed) {
    SimParams p;
    p.frames = holeTo + 40;
    p.gop = 48;
    p.decodeMs = 8.0;
    p.seekMs = 60.0;
    p.startAt = startAt;
    p.markGaps = fixed;
    for (int64_t f = 0; f < p.frames; ++f) {
        if (f < holeFrom || f > holeTo) p.streamFrames.push_back(f);
    }
    return p;
}

void windowOfAbsentFramesDoesNotStall() {
    // Asked in order from just before the hole, the previous frame (3367) stands in for 3368.
    SimParams a = holeAt(3368, 3374, 3366, true);
    const SimResult ra = simulate(a);
    report("hole 3368..3374, from 3366", a, ra);
    CHECK(!ra.timedOut);
    CHECK(ra.shown.count(3368) != 0 && ra.shown.at(3368) == 3367);
    CHECK(ra.wrongSubstitutes == 0);
    // Cut into the hole with nothing held: the next real frame (3375, 7 away) stands in; nothing waits for 3368.
    SimParams b = holeAt(3368, 3374, 3368, true);
    const SimResult rb = simulate(b);
    report("hole 3368..3374, cut at 3368", b, rb);
    CHECK(!rb.timedOut);
    CHECK(rb.shown.count(3368) != 0 && rb.shown.at(3368) == 3375);
    CHECK(rb.consumed == b.frames - 3368);
    // Without the fix this deadlocks (the decoder idles with the window all absent).
    SimParams c = holeAt(3368, 3374, 3368, false);
    const SimResult rc = simulate(c);
    report("hole 3368..3374, before", c, rc);
    CHECK(rc.timedOut);
}

// ---- Mixed frame rates, as the export of a 60 fps project with 30, 27 and VFR clips meets them -------------------------------------------
// Frames present in a stream of `num`/`den` fps on a 60 fps timeline, by the production pts -> frame rule (round half up, integer maths).
std::vector<int64_t> streamOn60(int64_t num, int64_t den, int64_t frames, int64_t jitterUs = 0) {
    std::vector<int64_t> out;
    for (int64_t i = 0;; ++i) {
        int64_t pts = uv::decode::frameToPtsUs(i, {num, den});
        // Deterministic VFR jitter: up to +-jitterUs, never reordering the pictures.
        if (jitterUs != 0) pts += ((i * 5) % 7 - 3) * jitterUs / 3;
        const int64_t frame = uv::decode::ptsUsToFrame(pts, {60, 1});
        if (frame >= frames) break;
        if (out.empty() || frame > out.back()) out.push_back(frame);  // two pictures on one timeline frame: the exporter shows the first
    }
    return out;
}

SimParams streamParams(int64_t num, int64_t den, int64_t jitterUs, double drawMs = 8.0) {
    SimParams p;
    p.frames = 600;
    p.gop = 60;
    p.decodeMs = 8.0;
    p.seekMs = 60.0;
    p.drawMs = drawMs;
    p.streamFrames = streamOn60(num, den, p.frames, jitterUs);
    return p;
}

// pts -> frame ties: 24 fps on a 60 fps timeline puts every second picture on an exact .5 (1.5, 3.5, ...), 30 fps never does.
void ptsTiesRoundHalfUpAndStayMonotonic() {
    using uv::decode::Rational;
    CHECK(uv::decode::ptsUsToFrame(25000, Rational{60, 1}) == 2);  // 1.5 -> 2
    CHECK(uv::decode::ptsUsToFrame(24999, Rational{60, 1}) == 1);  // just below the tie
    CHECK(uv::decode::ptsUsToFrame(75000, Rational{60, 1}) == 5);  // 4.5 -> 5
    CHECK(uv::decode::ptsUsToFrame(0, Rational{60, 1}) == 0);
    for (const int64_t num : {24, 25, 27, 30, 48}) {
        int64_t previous = -1;
        for (int64_t i = 0; i < 5000; ++i) {
            const int64_t frame = uv::decode::ptsUsToFrame(uv::decode::frameToPtsUs(i, {num, 1}), {60, 1});
            CHECK(frame >= previous);  // never goes back
            CHECK(frame >= (i * 60) / num && frame <= (i * 60) / num + 1);
            previous = frame;
        }
    }
    // The round trip at the timeline's own rate is the identity.
    for (int64_t f = 0; f < 5000; ++f) CHECK(uv::decode::ptsUsToFrame(uv::decode::frameToPtsUs(f, {60, 1}), {60, 1}) == f);
    CHECK(uv::decode::ptsUsToFrame(uv::decode::frameToPtsUs(7, {30000, 1001}), {30000, 1001}) == 7);
}

void tieAndJitteredStreamsDoNotSeekPerMissingFrame() {
    struct Case {
        const char* name;
        int64_t num, den, jitterUs;
    };
    // 24 fps hits exact .5 ties; 27 fps has uneven gaps (2, 2, 3 ...); the VFR cases drift +-5 ms around their nominal rate.
    const Case cases[] = {{"24 fps (exact ties) on 60", 24, 1, 0}, {"27 fps on 60", 27, 1, 0},
                          {"30 fps VFR +-5 ms on 60", 30, 1, 5000}, {"27 fps VFR +-5 ms on 60", 27, 1, 5000},
                          {"23.976 on 60", 24000, 1001, 0}};
    for (const Case& c : cases) {
        SimParams p = streamParams(c.num, c.den, c.jitterUs);
        const SimResult r = simulate(p);
        report(c.name, p, r);
        CHECK(!r.timedOut);
        CHECK(r.consumed == p.frames);
        CHECK(r.seeks == 1);  // the first one only
        CHECK(r.wrongSubstitutes == 0);
        CHECK(r.lost == 0);
        CHECK(r.fps() >= 0.6 * idealFps(p));  // gaps cost a little, a seek per gap would cost a lot
        p.markGaps = false;
        const SimResult before = simulate(p);
        CHECK(before.seeks > 50);  // the model still reproduces the old thrash, so this test would notice a regression
    }
}

// Two decoders at once (a 30 fps and a 27 fps clip stacked as two layers): the consumer draws both for every timeline frame, so each
// decoder sees a consumer that is twice as slow. Each must still seek once. (Each decoder is modelled on its own; the shared file lock
// and codec contention of a device are what scripts/qa-smoke.sh measures.)
void twoDecodersEachSeekOnce() {
    for (const double drawMs : {16.0, 24.0}) {
        for (const int64_t rate : {30, 27}) {
            SimParams p = streamParams(rate, 1, 0, drawMs);
            const SimResult r = simulate(p);
            report("two layers, one decoder's view", p, r);
            CHECK(!r.timedOut);
            CHECK(r.consumed == p.frames);
            CHECK(r.seeks == 1);
            CHECK(r.wrongSubstitutes == 0);
        }
    }
}

// A decoder error names the asset it came from once the engine tags it; before that it names none. The editor relies on this to
// find out which file went away when a drive is pulled while the project is open.
void errorsCarryTheirAsset() {
    uv::decode::Error plain{uv::decode::Status::IoError, "seek failed"};
    CHECK(plain.asset == -1);
    uv::decode::Error tagged = plain;
    tagged.asset = 7;
    CHECK(tagged.asset == 7);
    CHECK(tagged.code == uv::decode::Status::IoError && tagged.message == "seek failed");
}

// A decoder that gave up is told apart from one that only reported something: the editor opens the first again. It used to be
// reported like any other error and left open, which kept the whole preview black until the app was restarted (docs/QA.md, D30).
void aStoppedDecoderIsToldApart() {
    using uv::decode::Status;
    uv::decode::Error stopped{Status::CodecError, "dequeue failed"};
    stopped.decoderStopped = true;
    const uv::decode::Error seen = uv::decode::previewError(stopped, 4);
    CHECK(seen.code == Status::DecoderStopped && seen.asset == 4 && seen.message == "dequeue failed");
    CHECK(static_cast<int>(Status::DecoderStopped) == 10);  // PreviewErrorCode.DecoderStopped in Kotlin
    const uv::decode::Error running = uv::decode::previewError(uv::decode::Error{Status::IoError, "stream ends early"}, 4);
    CHECK(running.code == Status::IoError && running.asset == 4);
}

}  // namespace

int main() {
    errorsCarryTheirAsset();
    aStoppedDecoderIsToldApart();
    sequentialLongGopIsOneSeekAndNearIdeal();
    sequentialShortGopIsOneSeek();
    decodeBoundAndDrawBoundBothNearIdeal();
    manyInFlightReproducesTheSlowdown();
    scrubBackSeeksOnce();
    jumpForwardBeyondOneGopSeeksOnce();
    lowRateClipsDoNotSeekPerMissingFrame();
    lowRateClipJumpSeeksOnce();
    windowOfAbsentFramesDoesNotStall();
    ptsTiesRoundHalfUpAndStayMonotonic();
    tieAndJitteredStreamsDoNotSeekPerMissingFrame();
    twoDecodersEachSeekOnce();
    if (g_failures == 0) std::puts("all decode simulation tests passed");
    return g_failures == 0 ? 0 : 1;
}
