// mixer.h : plays sounds in the formats of FMOD Studio, CRIWARE and Wwise. The decoders are vgmstream's (native/vgmstream, ISC licence)
// and Xiph's Vorbis (native/vorbis, BSD licence); what is played when, and how loud, is decided by fmod.cpp, cri.cpp and wwise.cpp.
#pragma once
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
namespace sound {
constexpr int RATE = 48000, BLOCK = 480;   // ten thousandths of a second at a time

/// Where a sound lies: in a part of a file or of memory. `kind` is the ending vgmstream knows the format by.
struct File {
    std::string path; std::shared_ptr<const std::vector<uint8_t>> memory; int64_t at = 0, size = 0; std::string kind; int sub = 0;
    uint64_t key = 0; uint16_t subkey = 0;   // for sounds the game itself unlocks
    std::string id() const;
};
struct Facts { int channels = 0, rate = 0; int64_t frames = 0, loopStart = 0, loopEnd = 0; bool loops = false; };
/// What is known about a sound without decoding it; remembered.
bool facts(const File &f, Facts &out);
/// A file as Windows finds it: without regard to capitals. Empty if there is none.
std::string found(const std::string &path);
bool load(const std::string &path, std::vector<uint8_t> &out, int64_t at = 0, int64_t size = -1); int64_t length(const std::string &path);

enum class Loop { ONCE, WHOLE, OWN };   // OWN: at the points written in the file, if there are any
struct Source;
struct Voice {
    // set by whoever plays it, under the lock
    float gain[2][2] = {{1, 0}, {0, 1}};   // [channel of the sound][left, right]
    float speed = 1; bool paused = false; int64_t begin = 0;   // `begin`: when, by the mixer's clock
    void stop(int fadeFrames = 256, int64_t at = 0) { if (!ending) { ending = true; fade = fadeFrames < 1 ? 1 : fadeFrames; endAt = at; } }
    bool ready() const; bool done() const { return finished; }
    /// Frames of the sound itself that were heard.
    int64_t position() const { return heard; } const Facts &about() const { return known; }
    float level() const { return peak; }
    // the mixer's own
    std::shared_ptr<Source> source; Facts known; bool ending = false; int fade = 0; int64_t endAt = 0; std::atomic<bool> finished{false}; std::atomic<int64_t> heard{0};
    double at = 0; float was[2][2] = {}; bool started = false; int fading = -1; float peak = 0;
};
using V = std::shared_ptr<Voice>;

/// Held while anything about what is played changes.
extern std::recursive_mutex lock;
/// Counts frames since the start.
int64_t clock();
/// What is heard right now by that count: between two blocks it goes on evenly, and what still waits for the loudspeaker is taken off.
int64_t audible();
/// Makes a voice and lets it load; it is heard from `begin` on once it is in the mixer (`play`).
V prepare(const File &f, Loop loop = Loop::ONCE, int64_t from = 0);
void play(const V &v);
/// Called for every block before it is mixed, under the lock.
void every(std::function<void(int frames)> f);
void open(); enum { BY_GAME = 1, BY_APP = 2 }; void pause(bool on, int who = BY_GAME); float loudness(); int voices();
/// A line for the game's log, where problem reports pick it up.
void say(const char *form, ...) __attribute__((format(printf, 1, 2)));
inline float db(float d) { return d <= -80 ? 0 : __builtin_powf(10, d / 20); }
}
