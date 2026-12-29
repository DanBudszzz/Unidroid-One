// bank.h : what is in a bank of FMOD Studio. The layout of the chunks was learned from FModBankParser (Masusder, Apache License 2.0),
// which found it out from public SDKs, documentation and games. Only what is needed to play an event is kept.
#pragma once
#include <cstdint>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>
namespace fmodbank {

struct Guid {
    uint32_t a = 0, b = 0, c = 0, d = 0;
    bool operator==(const Guid &o) const { return a == o.a && b == o.b && c == o.c && d == o.d; }
    bool operator!=(const Guid &o) const { return !(*this == o); }
    explicit operator bool() const { return a | b | c | d; }
};
struct Hash { size_t operator()(const Guid &g) const { return g.a ^ (size_t)g.b << 16 ^ (size_t)g.c << 7 ^ (size_t)g.d << 29; } };
template <class T> using Map = std::unordered_map<Guid, T, Hash>;

struct Reader {   // never reads behind the end: what isn't there is 0
    const uint8_t *p; size_t at, end; int v = 0; bool ok = true;
    bool has(size_t n) { if (at + n <= end) return true; ok = false; at = end; return false; }
    template <class T> T get() { T x{}; if (has(sizeof(T))) { memcpy(&x, p + at, sizeof(T)); at += sizeof(T); } return x; }
    uint32_t u32() { return get<uint32_t>(); } int32_t i32() { return get<int32_t>(); } uint16_t u16() { return get<uint16_t>(); } uint8_t u8() { return get<uint8_t>(); } float f() { return get<float>(); }
    Guid guid() { return get<Guid>(); }
    uint32_t x16() { uint32_t l = u16(); if (l & 0x8000) l = (l & 0x7FFF) | (uint32_t)u16() << 15; return l; }
    std::string text() { uint32_t n = x16(); if (!n || !has(n)) return {}; std::string s((const char *)p + at, n); at += n; return s; }
    /// A list: how many (times two), the size of one, then all of them.
    template <class F> void list(F one) { uint32_t n = x16() >> 1; if (!n) return; u16(); for (uint32_t i = 0; i < n && ok; i++) one(); }
    /// The same with a size in front of each one.
    template <class F> void sized(F one) { uint32_t n = x16() >> 1; for (uint32_t i = 0; i < n && ok; i++) { uint32_t s = u16(); size_t next = at + s; one(); if (s && next <= end) at = next; } }
    std::vector<Guid> guids() { std::vector<Guid> r; list([&] { r.push_back(guid()); }); return r; }
};

/// One step of a condition: what follows from its kind.
struct Step { int kind; uint32_t n = 0; Guid id; float low = 0, high = 0; };
struct Box { Guid what; uint32_t start = 0, length = 0; };
struct Range { Guid param; float low = 0, high = 0; bool with = false; };   // one parameter between two values
struct Strip { float volume = 0, pitch = 0; std::vector<Guid> vcas; };
struct Bus { Guid id, to; int kind = 0; Strip strip; std::vector<Guid> before, after; int most = 0; };   // kind: the chunk it came from
struct Wave { int bank = 0, sub = 0, loading = 0; };
struct Instrument {
    Guid id, timeline, control, to, wave, event; int kind = 0;   // kind: the chunk it came from
    float volume = 1, pitch = 0, chance = 100, delayLow = 0, delayHigh = 0, seek = 0, seekPart = 0, autoPitch = 0, duration = 0, value = 0, intensity = 0;
    int loops = 0, flags = 0, quantity = 0, unit = 0, most = 0; uint32_t trim = 0, command = 0; std::string name;
    std::vector<Step> when; std::vector<std::pair<Guid, float>> list, stubs; int play = 0, select = 0;
    int spawn = 0, spawnMost = 0; float spawnLow = 0, spawnHigh = 0;
};
struct Marker { Guid id; uint32_t at = 0, length = 0; std::string name; };
struct Tempo { uint32_t at; float bpm; int upper, lower; };
struct Timeline { std::vector<Box> free, locked; std::vector<std::pair<uint32_t, std::vector<Step>>> sustain; std::vector<Marker> markers; std::vector<Tempo> tempo; };
struct Transition { Guid id, to; uint32_t start = 0, end = 0, flags = 0; std::vector<Step> when; std::vector<Range> ranges; float chance = 100; int unit = 0, quantity = 0; uint32_t length = 0; };
struct Layout { Guid id, param; std::vector<Guid> instruments; struct T { Guid what; float low, high; bool with; }; std::vector<T> boxes; uint32_t flags = 0; };
struct Param { Guid id; uint32_t flags = 0, type = 0; std::string name; float low = 0, high = 1, first = 0, speed = 0, up = 0, down = 0; std::vector<std::string> labels; };
struct Point { float x, y, shape; uint32_t type; };
struct Curve { Guid id, owner; std::vector<Point> points; };
struct Controller { Guid id, owner, curve; int property = 0; };
struct Property { int index; Guid mapping; std::vector<Guid> controllers, modulators; };
struct Modulator { Guid id, owner; int property = 0, type = 0, kind = 0; float a[11] = {}; uint32_t shape = 0, flags = 0; };
struct Event {
    Guid id, snapshot, timeline, input, master; int most = 0, priority = 0, behavior = 0; std::vector<Guid> layouts, tracks, direct; std::vector<uint64_t> ids; float doppler = 1, cooldown = 0; uint32_t flags = 0; float near = -1, far = -1;
    std::vector<std::pair<std::string, float>> numbers; std::vector<std::pair<std::string, std::string>> texts;
};
struct Vca { Guid id; std::vector<Guid> strips; Strip strip; };
struct Effect { Guid id; int kind = 0; uint32_t type = 0; std::string plugin; std::vector<std::pair<int, float>> values; Guid to; float level = 0, wet = 0; uint32_t flags = 0; };   // SEFB: a share of the signal goes to another bus
struct Shot { Guid what; uint32_t entry, target; float value; };
struct Snapshot { Guid id; int priority = 0; std::vector<Shot> list; float intensity = 100; int method = 0; bool blend = false; };
struct Names { std::vector<std::pair<uint32_t, uint32_t>> nodes; std::vector<Guid> ids; std::vector<uint8_t> blob; std::vector<uint32_t> leaf, parent; };

struct Bank {
    Guid id; int version = 0; std::vector<std::pair<uint32_t, uint32_t>> sounds;   // where the FSB5 parts lie in the file
    Map<Event> events; Map<Bus> buses; Map<Timeline> timelines; Map<Transition> transitions; Map<Instrument> instruments; Map<Wave> waves; Map<Param> params; Map<Modulator> modulators; Map<Curve> curves;
    Map<Controller> controllers; Map<Layout> layouts; Map<Snapshot> snapshots; Map<Vca> vcas; Map<Effect> effects; Map<std::vector<std::pair<float, float>>> mappings; std::vector<Property> properties; Names names; Map<uint32_t> hashes;
    std::vector<uint64_t> keys; std::vector<uint32_t> places; int tableBank = -1;   // sounds looked up by name (texts read aloud)
    bool read(const uint8_t *p, size_t size);
};
/// The name of the n-th thing in a table of names.
std::string name(const Names &n, size_t i);
}
