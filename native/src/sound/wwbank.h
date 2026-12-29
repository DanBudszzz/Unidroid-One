// wwbank.h : what is inside a Wwise sound bank (.bnk) or package (.pck). How the files are laid out was learned from wwiser (ISC licence).
#pragma once
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>
namespace ww {
/// The properties that are used; each version of Wwise numbers them its own way.
enum Prop : uint8_t { VOLUME, PITCH, BUS_VOLUME, GAIN, OUT_VOLUME, PAN_X, PAN_Y, DELAY, TRANSITION, CHANCE, LOOP, INITIAL_DELAY, ATTENUATION, SPEED, OTHER };
struct Value { Prop what; uint32_t raw; }; struct Range { Prop what; float low, high; };
/// Written as a whole number or as a fraction, which differs between versions; the two never look alike.
inline float number(uint32_t raw) { int32_t i = (int32_t)raw; if (i > -0x1000000 && i < 0x1000000) return (float)i; float f; memcpy(&f, &raw, 4); return f; }
inline float fraction(uint32_t raw) { float f; memcpy(&f, &raw, 4); return f; }

float ease(float t, float a, float b, uint32_t how);   // from `a` to `b`, `t` from 0 to 1, along one of Wwise's ten curves
struct Point { float x, y; uint32_t how; };
struct Curve { std::vector<Point> points; int scale = 0; float operator()(float x) const; };   // with scale 2 the answer is in dB
struct Rtpc { uint32_t id = 0; int type = 0; Prop what = OTHER; Curve curve; };
struct States { uint32_t group = 0; std::map<uint32_t, uint32_t> named; std::map<uint32_t, std::vector<Value>> own; };
struct Media { uint32_t plugin = 0, id = 0; int stream = 0; bool local = false; };   // stream: 0 in the bank, 1 only its beginning, 2 a file of its own
struct Fade { int time = 0; uint32_t how = 4; int offset = 0; };

struct Clip { uint32_t track = 0, media = 0, event = 0; double at = 0, trim = 0, cut = 0, length = 0; };   // milliseconds
struct Automation { uint32_t clip = 0; int type = 0; Curve curve; };                                      // type: 0 volume, 3 fade in, 4 fade out
struct Rule {
    std::vector<uint32_t> from, to; Fade out, in; uint32_t sync = 0, cue = 0, entryCue = 0, jump = 0; int jumpType = 0, entry = 0; bool post = false, pre = false;
    uint32_t segment = 0; Fade segmentIn, segmentOut; bool segmentPre = false, segmentPost = false;
};
struct Item { uint32_t segment = 0, id = 0; int type = -1, loop = 1, low = 0, high = 0; uint32_t weight = 0; int avoid = 0; bool weighted = false, shuffle = false; std::vector<Item> items; };
struct Cue { uint32_t id = 0; double at = 0; std::string name; };
struct Stinger { uint32_t trigger = 0, segment = 0, sync = 0, cue = 0; };
struct Branch { uint32_t key = 0, node = 0; std::vector<Branch> next; };
struct Sync { uint32_t group = 0; bool state = false; };
struct Score {   // what only music has
    double grid = 1000, gridOffset = 0; float tempo = 120; int beats = 4, beatValue = 4; bool ownMeter = false; std::vector<Stinger> stingers;
    double length = 0; std::vector<Cue> cues;                                                                                             // a segment
    std::vector<Media> media; std::vector<Clip> clips; std::vector<Automation> automations; int tracks = 0, type = 0; Sync by; uint32_t other = 0; std::vector<uint32_t> per; Fade out, in;   // a track
    std::vector<Rule> rules; std::vector<Item> list; std::vector<Sync> path; Branch tree; bool goesOn = true, weighted = false;            // playlists and switches
};
struct Layer { uint32_t id = 0, by = 0; int type = 0; std::vector<Rtpc> rtpcs; std::vector<std::pair<uint32_t, Curve>> parts; };
struct Choice { uint32_t node = 0; bool firstOnly = false, goesOn = false, stops = false; int out = 0, in = 0; };
struct Duck { uint32_t bus = 0; float volume = 0; int out = 0, in = 0; uint32_t how = 4; };
enum Kind : uint8_t { STATE = 1, SOUND, ACTION, EVENT, RANDOM, SWITCH, MIXER, BUS, LAYERS, SEGMENT, TRACK, MUSIC_SWITCH, MUSIC_LIST, FALLOFF, DIALOGUE, EFFECT = 0x40, OTHER_KIND = 0x41 };
struct Node {
    uint32_t id = 0, parent = 0, bus = 0; Kind kind = OTHER_KIND; std::vector<Value> values; std::vector<Range> ranges; std::vector<Rtpc> rtpcs; std::vector<States> states;
    bool ownPlace = false, inSpace = false, falls = false; int turning = 0; uint32_t falloff = 0; bool ownPath = false; float vertex[3] = {};
    int most = 0; bool dropNew = false, everywhere = false;
    Media media; std::vector<uint32_t> children;                                                                                          // sounds; whatever has children
    std::vector<std::pair<uint32_t, int>> list; int loop = 1, loopLow = 0, loopHigh = 0, avoid = 0, transition = 0; float time = 0, timeLow = 0, timeHigh = 0; bool sequence = false, shuffle = false, weighted = false, restart = false, backwards = false, goesOn = false, shared = false;
    Sync by; uint32_t other = 0; std::map<uint32_t, std::vector<uint32_t>> choices; std::vector<Choice> choice;                             // a switch
    std::vector<Layer> layers; std::vector<Duck> ducks; int recovery = 0;
    uint32_t type = 0, target = 0; bool onBus = false; uint32_t how = 4; int meaning = 0; float base = 0, low = 0, high = 0; uint32_t group = 0, state = 0; std::vector<uint32_t> except; bool relative = false;   // an action
    std::vector<uint32_t> actions; bool cone = false; float inside = 0, outside = 0, coneVolume = 0; int curve = -1; std::vector<Curve> curves;  // an event; a falloff
    float silence = 0, silenceLow = 0, silenceHigh = 0; std::unique_ptr<Score> music; std::vector<Sync> path; Branch tree;
    const Value *value(Prop p) const { for (auto &v : values) if (v.what == p) return &v; return nullptr; } float get(Prop p, float other = 0) const { auto *v = value(p); return v ? fraction(v->raw) : other; } float whole(Prop p, float other = 0) const { auto *v = value(p); return v ? number(v->raw) : other; }
};
struct Bank {
    uint32_t id = 0, version = 0, language = 0; std::unordered_map<uint32_t, std::shared_ptr<Node>> nodes; std::unordered_map<uint32_t, std::pair<int64_t, int64_t>> media; int misread = 0;
    std::vector<std::pair<uint32_t, float>> params; std::map<uint32_t, int> builtIn; std::map<uint32_t, int> stateTimes; std::map<std::pair<uint32_t, uint64_t>, int> stateChanges; struct Mapped { uint32_t param; std::vector<std::pair<float, uint32_t>> steps; }; std::map<uint32_t, Mapped> mapped;
    /// `read(at, size, out)` gives a piece of the file. False if this is no bank, or one of a version that isn't known.
    template <class R> bool open(R read, int64_t size) {
        std::vector<uint8_t> h; for (int64_t at = 0; at + 8 <= size;) {
            if (!read(at, 8, h)) break; uint32_t n; memcpy(&n, &h[4], 4); char tag[5] = {}; memcpy(tag, h.data(), 4); at += 8; if (at + n > size) n = (uint32_t)(size - at);
            if (!strcmp(tag, "DATA")) data = at; else { std::vector<uint8_t> b; if (!read(at, n, b)) break; if (!part(tag, b.data(), n)) return false; } at += n;
        }
        for (auto &m : media) m.second.first += data; return version != 0;
    }
private:
    int64_t data = 0; bool feedback = false; bool part(const char *tag, const uint8_t *p, size_t n);
};
/// The number Wwise knows a name by.
inline uint32_t hash(const char *s) { uint32_t h = 2166136261u; for (; *s; s++) { char c = *s; if (c >= 'A' && c <= 'Z') c += 32; h = h * 16777619u ^ (uint8_t)c; } return h; }
}
