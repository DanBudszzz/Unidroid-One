// cri.cpp : answers to the functions a game calls in CRIWARE's sound library (ADX2) and plays its cue sheets (.acb, .awb) on the mixer.
// Written from the public function names and from what is in the files; what is known about these came from vgmstream (ISC licence).
// Left out: films (.usm), packed folders (.cpk), effects, AISAC curves, blocks that wait for a beat, and calls back into the game.
#include "space.h"
#include <cstring>
#include <map>
#include <set>
#include <unordered_set>
#define FN extern "C" __attribute__((visibility("default")))
namespace {
using namespace sound; using Lock = std::lock_guard<std::recursive_mutex>; using Bytes = std::shared_ptr<const std::vector<uint8_t>>;
struct Span { const uint8_t *p = nullptr; size_t n = 0; };
static uint32_t be(const uint8_t *p, int n) { uint32_t v = 0; while (n--) v = v << 8 | *p++; return v; } static uint32_t le(const uint8_t *p, int n) { uint32_t v = 0; for (int i = 0; i < n; i++) v |= (uint32_t)p[i] << (8 * i); return v; }

// ---- the tables all of CRIWARE's files are made of -------------------------------------------------------------------------------
struct Utf {
    struct Col { std::string name; int type; bool each; size_t at; }; Span b; std::vector<Col> cols; size_t rows = 0, texts = 0, data = 0; int width = 0, count = 0; bool ok = false;
    static int size(int t) { static const int s[] = {1, 1, 2, 2, 4, 4, 8, 8, 4, 8, 4, 8, 16}; return t < 13 ? s[t] : 0; }
    Utf() = default;
    explicit Utf(Span s) {
        if (s.n < 32 || memcmp(s.p, "@UTF", 4)) return; size_t all = be(s.p + 4, 4) + 8; b = {s.p, std::min(all, s.n)}; rows = 8 + be(b.p + 10, 2); texts = 8 + be(b.p + 12, 4); data = 8 + be(b.p + 16, 4); int n = (int)be(b.p + 24, 2); width = (int)be(b.p + 26, 2); count = (int)be(b.p + 28, 4); size_t p = 32, w = 0;
        for (int i = 0; i < n; i++) { if (p + 5 > b.n) return; int f = b.p[p++]; Col c{"", f & 15, false, 0}; if (f & 0x10) { c.name = text(be(b.p + p, 4)); p += 4; } if (f & 0x20) { c.at = p; p += size(c.type); } if (f & 0x40) { c.each = true; c.at = w; w += size(c.type); } if (f & 0x60) cols.push_back(c); }
        if (width > 0) count = (int)std::min<size_t>(count, (b.n - std::min(b.n, rows)) / width); ok = true;
    }
    std::string text(size_t o) const { o += texts; std::string r; while (o < b.n && b.p[o]) r += (char)b.p[o++]; return r; }
    const Col *col(const char *n) const { for (auto &c : cols) if (c.name == n) return &c; return nullptr; }
    const uint8_t *cell(int r, const Col *c) const { if (!c || r < 0 || r >= count) return nullptr; size_t o = c->each ? rows + (size_t)r * width + c->at : c->at; return o + size(c->type) <= b.n ? b.p + o : nullptr; }
    double num(int r, const char *n, double other = 0) const { auto *c = col(n); auto *p = cell(r, c); if (!p) return other; switch (c->type) { case 0: return *p; case 1: return (int8_t)*p; case 2: return be(p, 2); case 3: return (int16_t)be(p, 2); case 4: return be(p, 4); case 5: return (int32_t)be(p, 4); case 8: { uint32_t u = be(p, 4); float f; memcpy(&f, &u, 4); return f; } default: return other; } }
    int whole(int r, const char *n, int other = 0xFFFF) const { return (int)num(r, n, other); }
    std::string str(int r, const char *n) const { auto *c = col(n); auto *p = cell(r, c); return p && c->type == 10 ? text(be(p, 4)) : ""; }
    Span blob(int r, const char *n) const { auto *c = col(n); auto *p = cell(r, c); if (!p || c->type != 11) return {}; size_t o = data + be(p, 4), z = be(p + 4, 4); return z && o + z <= b.n ? Span{b.p + o, z} : Span{}; }
    Utf table(const char *n) const { return Utf(blob(0, n)); }
};
/// One command after another: a number, how many bytes follow, the bytes.
template <class F> static void commands(Span s, F f) { for (size_t p = 0; p + 3 <= s.n;) { int c = (int)be(s.p + p, 2), z = s.p[p + 2]; p += 3; if (p + z > s.n) return; f(c, s.p + p, z); p += z; } }

// ---- wave banks and cue sheets ----------------------------------------------------------------------------------------------------
static uint64_t theKey = 0;   // the game's own, given by itself (criWareUnity_SetDecryptionKey)
struct Awb {
    std::string name; File f; std::map<int, std::pair<int64_t, int64_t>> parts; uint16_t subkey = 0;
    bool open(const File &from) {
        f = from; std::vector<uint8_t> h; auto get = [&](int64_t at, int64_t n) { if (f.memory) { if (f.at + at + n > (int64_t)f.memory->size()) return false; h.assign(f.memory->begin() + f.at + at, f.memory->begin() + f.at + at + n); return true; } return load(f.path, h, f.at + at, n) && (int64_t)h.size() == n; };
        if (!get(0, 16) || memcmp(h.data(), "AFS2", 4)) return false; int wide = h[5], ids = (int)le(&h[6], 2), n = (int)le(&h[8], 4), align = std::max(1, (int)le(&h[12], 2)); subkey = (uint16_t)le(&h[14], 2); if (n < 1 || n > 1 << 20 || wide < 2 || wide > 4 || ids < 2 || !get(16, (int64_t)n * ids + (int64_t)(n + 1) * wide)) return false;
        for (int i = 0; i < n; i++) { const uint8_t *o = &h[(size_t)n * ids + (size_t)i * wide]; int64_t a = le(o, wide), b = le(o + wide, wide); a = (a + align - 1) / align * align; if (b > a) parts[(int)le(&h[(size_t)i * ids], 2)] = {a, b - a}; } return true;
    }
    bool part(int id, File &out) const {
        auto it = parts.find(id); if (it == parts.end()) return false; out = f; out.at += it->second.first; out.size = it->second.second; uint8_t h[4] = {}; if (out.memory) memcpy(h, out.memory->data() + out.at, 4); else { std::vector<uint8_t> v; if (!load(out.path, v, out.at, 4) || v.size() < 4) return false; memcpy(h, v.data(), 4); }
        out.kind = h[0] == 0x80 && h[1] == 0 ? ".adx" : ".hca"; out.sub = 0; out.key = theKey; out.subkey = subkey; return true;
    }
};
struct Category { int64_t id = -1; std::string name; float volume = 1, base = 1; bool mute = false, paused = false, solo = false; float rest = 0; int group = 0; };
static std::vector<std::unique_ptr<Category>> categories; static Bytes acfBytes; static Utf acf;
static Category *category(const char *name) { std::string n = name ? name : ""; for (auto &c : categories) if (c->name == n) return c.get(); categories.push_back(std::make_unique<Category>()); categories.back()->name = n; return categories.back().get(); }
static Category *category(int64_t id, bool make = true) { id = (uint32_t)id; for (auto &c : categories) if (c->id == id) return c.get(); if (!make) return nullptr; categories.push_back(std::make_unique<Category>()); categories.back()->id = id; return categories.back().get(); }
static float volumeIn(Span s) { float v = 1; commands(s, [&](int c, const uint8_t *p, int n) { if (c == 87 && n >= 2) v *= be(p, 2) / 1000.f; }); return v; }

struct Sheet {
    Bytes bytes; std::string name; Utf head, cues, names, waves, synths, sequences, tracks, events, synthCommands, sequenceCommands, trackCommands, blockSets, blocks, strings; std::vector<std::string> cueNames; Awb inside; std::vector<Awb> outside; float volume = 1; std::map<int64_t, int> turns;
    bool open(Bytes b, const std::string &awb) {
        bytes = b; head = Utf({b->data(), b->size()}); if (!head.ok || !head.col("CueTable")) return false; name = head.str(0, "Name"); volume = (float)head.num(0, "AcbVolume", 1);
        cues = head.table("CueTable"); names = head.table("CueNameTable"); waves = head.table("WaveformTable"); synths = head.table("SynthTable"); sequences = head.table("SequenceTable"); tracks = head.table("TrackTable"); blockSets = head.table("BlockSequenceTable"); blocks = head.table("BlockTable"); strings = head.table("StringValueTable");
        Utf all = head.table("CommandTable"); auto one = [&](const char *n) { Utf t = head.table(n); return t.ok ? t : all; }; events = one("TrackEventTable"); synthCommands = one("SynthCommandTable"); sequenceCommands = one("SeqCommandTable"); trackCommands = one("TrackCommandTable");
        cueNames.resize(cues.count); for (int i = 0; i < names.count; i++) { int k = names.whole(i, "CueIndex"); if (k >= 0 && k < cues.count) cueNames[k] = names.str(i, "CueName"); }
        Span in = head.blob(0, "AwbFile"); if (in.p) { File f; f.memory = b; f.at = in.p - b->data(); f.size = in.n; inside.open(f); } if (!awb.empty()) attach(awb, ""); return true;
    }
    bool attach(const std::string &path, const std::string &as) { File f; f.path = found(path); if (f.path.empty()) { say("cri: no %s", path.c_str()); return false; } Awb a; a.name = as; if (!a.open(f)) { say("cri: %s can't be read", path.c_str()); return false; } if (as.empty()) outside.insert(outside.begin(), a); else outside.push_back(a); return true; }
    int byName(const char *n) const { if (n) for (size_t i = 0; i < cueNames.size(); i++) if (cueNames[i] == n) return (int)i; return -1; }
    int byId(int id) const { for (int i = 0; i < cues.count; i++) if (cues.whole(i, "CueId", -1) == id) return i; return -1; }
    bool wave(int i, File &out) const {
        if (i < 0 || i >= waves.count) return false; int stream = waves.whole(i, "Streaming", 0), old = waves.whole(i, "Id"), mem = waves.whole(i, "MemoryAwbId", old), out_ = waves.whole(i, "StreamAwbId", old), port = waves.whole(i, "StreamAwbPortNo", 0);
        if (stream && out_ != 0xFFFF) { if (port < (int)outside.size() && outside[port].part(out_, out)) return true; for (auto &a : outside) if (a.part(out_, out)) return true; } return mem != 0xFFFF && inside.part(mem, out);   // the start of a streamed sound may also lie inside: only used if the rest is missing
    }
};
struct Piece { File file; float gain; int64_t delay; V v; };

struct Emitter { Place where; float near = 0, far = 0, volume = 1; }; struct Listener { Place where; };
struct Player; struct Setup { float volume = 1, pitch = 0, angle = 0, panVolume = 1, attack = 0, release = 0; int pan = 0, loops = -1, block = 0; int64_t start = 0; std::set<Category *> cats; Emitter *source = nullptr; Listener *ear = nullptr; };
struct Playback {
    uint32_t id; Player *by; Setup q; std::vector<Piece> pieces; int state = 1; bool paused = false, held = false, ending = false, touched = false; int waited = 0; int64_t passed = 0, length = 0, last = -1, wait = 0; float fade = 1, step = 0; int64_t fadeWait = 0; std::shared_ptr<Sheet> sheet; int cue = -1, block = -1, nextBlock = -1; int64_t blockEnd = 0; std::set<Category *> cats; float gain = 1;
    ~Playback() { for (auto &p : pieces) if (p.v) p.v->stop(480); }
};
struct Player { Setup q; std::shared_ptr<Sheet> sheet; int cue = -1; File file; bool hasFile = false, paused = false, stopped = true, fader = false; int fadeIn = 0, fadeOut = 0, fadeInOffset = 0, fadeOutDelay = 0; uint32_t last = 0; };
struct Loader { std::shared_ptr<Sheet> sheet; int status = 0; };

static std::unordered_set<const void *> living; static std::map<const void *, std::shared_ptr<Sheet>> sheets; static std::vector<std::shared_ptr<Playback>> playbacks; static uint32_t lastId = 0; static Listener *ear = nullptr;
template <class T> static T *alive(void *p) { return p && living.count(p) ? (T *)p : nullptr; }
template <class T> static T *born(T *p) { living.insert(p); return p; }
static std::shared_ptr<Sheet> sheet(void *h) { auto it = sheets.find(h); return it == sheets.end() ? nullptr : it->second; }
static float dice() { static uint32_t x = 88172645u ^ (uint32_t)time(nullptr); x ^= x << 13; x ^= x >> 17; x ^= x << 5; return (float)(x >> 8) / (1 << 24); }

// ---- from a cue to its sounds ------------------------------------------------------------------------------------------------------
/// Which of several parts are played: all, one after another with every start, or one by chance.
static std::vector<int> pick(Sheet &s, int64_t who, int type, int n, Span weights) {
    std::vector<int> r; if (n < 1) return r; auto &t = s.turns[who];
    if (type == 0 || n == 1) { for (int i = 0; i < n; i++) r.push_back(i); return r; } if (type == 1 || type == 6) { r.push_back(t++ % n); return r; } if (type == 5 || type == 7 || type == 8) { r.push_back(0); return r; }
    auto w = [&](int i) { return weights.n >= (size_t)n * 2 ? (float)be(weights.p + i * 2, 2) : 1.f; }; float all = 0; for (int i = 0; i < n; i++) all += w(i); int k = 0; for (int tries = 0; tries < 8; tries++) { float d = dice() * all; for (k = 0; k < n - 1 && (d -= w(k)) >= 0;) k++; if (type == 3 || k + 1 != t) break; } t = k + 1; r.push_back(k); return r;
}
struct Gathering { Sheet &s; std::vector<Piece> &out; std::set<Category *> &cats; };
static void gather(Gathering g, int type, int index, float gain, int64_t delay, int depth);
static float heard(Gathering &g, Span s) {   // what a list of commands says about loudness, and which categories a cue belongs to
    float v = volumeIn(s); commands(s, [&](int c, const uint8_t *p, int n) { if (c == 111 && n >= 4 && !g.s.strings.str((int)be(p, 2), "StringValue").compare(0, 6, "Master")) v *= be(p + 2, 2) / 10000.f; if (c == 65) for (int i = 0; i + 4 <= n; i += 4) if (auto *k = category(be(p + i, 4), false)) g.cats.insert(k); }); return v;
}
static void track(Gathering g, int t, float gain, int64_t delay, int depth) {
    if (t < 0 || t >= g.s.tracks.count) return; int c = g.s.tracks.whole(t, "CommandIndex"), e = g.s.tracks.whole(t, "EventIndex"); if (c != 0xFFFF) gain *= heard(g, g.s.trackCommands.blob(c, "Command")); if (e == 0xFFFF) return;
    commands(g.s.events.blob(e, "Command"), [&](int c, const uint8_t *p, int n) { if (c == 2001 && n >= 4) delay += (int64_t)be(p, 4) * RATE / 1000; if ((c == 2000 || c == 2003 || c == 2004) && n >= 4) gather(g, (int)be(p, 2), (int)be(p + 2, 2), gain, delay, depth + 1); });
}
static void list(Gathering g, const Utf &t, int row, int64_t who, float gain, int64_t delay, int depth) {
    Span idx = t.blob(row, "TrackIndex"); int n = std::min((int)idx.n / 2, t.whole(row, "NumTracks", 0)); for (int k : pick(g.s, who, t.whole(row, "Type", 0), n, t.blob(row, "TrackValues"))) track(g, (int)be(idx.p + k * 2, 2), gain, delay, depth);
}
static void gather(Gathering g, int type, int i, float gain, int64_t delay, int depth) {
    if (depth > 12 || g.out.size() > 64) return;
    if (type == 1) { Piece p{{}, gain, delay, nullptr}; if (g.s.wave(i, p.file)) g.out.push_back(p); return; }
    if (type == 2 && i < g.s.synths.count) { int c = g.s.synths.whole(i, "CommandIndex"); if (c != 0xFFFF) gain *= heard(g, g.s.synthCommands.blob(c, "Command")); Span r = g.s.synths.blob(i, "ReferenceItems"); for (int k : pick(g.s, 2ll << 32 | i, g.s.synths.whole(i, "Type", 0), (int)r.n / 4, g.s.synths.blob(i, "TrackValues"))) gather(g, (int)be(r.p + k * 4, 2), (int)be(r.p + k * 4 + 2, 2), gain, delay, depth + 1); }
    if (type == 3 && i < g.s.sequences.count) { int c = g.s.sequences.whole(i, "CommandIndex"); if (c != 0xFFFF) gain *= heard(g, g.s.sequenceCommands.blob(c, "Command")); list(g, g.s.sequences, i, 3ll << 32 | i, gain, delay, depth); }
}
static int most(Sheet &s, int cue) { int r = 0; if (s.cues.whole(cue, "ReferenceType", 0) == 3) { int q = s.cues.whole(cue, "ReferenceIndex", 0), c = s.sequences.whole(q, "CommandIndex"); if (c != 0xFFFF) commands(s.sequenceCommands.blob(c, "Command"), [&](int k, const uint8_t *p, int n) { if (k == 79 && n >= 2) r = (int)be(p, 2); }); } return r; }

static void ready(Playback &b, size_t from = 0) {
    for (size_t k = from; k < b.pieces.size(); k++) { auto &p = b.pieces[k]; Facts f; if (!facts(p.file, f)) { static std::set<std::string> told; if (told.insert(p.file.path).second) say("cri: a sound of %s can't be read%s", b.sheet ? b.sheet->name.c_str() : p.file.path.c_str(), theKey ? "" : " (perhaps it is locked)"); continue; }
        int64_t at = b.q.start * f.rate / 1000 - p.delay * f.rate / RATE; int n = b.q.loops; bool own = f.loops && n != 0 && n != -2; if (!own && at >= f.frames) continue; p.v = prepare(p.file, own ? Loop::OWN : n == -3 ? Loop::WHOLE : Loop::ONCE, std::max<int64_t>(0, at));
        if (own && n > 0) p.v->endAt = (f.loopEnd + (int64_t)n * (f.loopEnd - f.loopStart)) * RATE / std::max(1, f.rate); }   // for now: how long; from when, once it starts
}
/// The sounds of one block of an adaptive cue, `delay` frames from now.
static void block(Playback &b, int k, int64_t delay) {
    int row = b.sheet->cues.whole(b.cue, "ReferenceIndex", 0); Span idx = b.sheet->blockSets.blob(row, "BlockIndex"); int n = (int)idx.n / 2; if (k < 0 || k >= n) return; int r = (int)be(idx.p + k * 2, 2); size_t had = b.pieces.size(); list({*b.sheet, b.pieces, b.cats}, b.sheet->blocks, r, 8ll << 32 | r, 1, delay, 0);
    int64_t start = b.q.start; b.q.start = 0; ready(b, had); b.q.start = start; b.block = k; int64_t len = (int64_t)(uint32_t)b.sheet->blocks.num(r, "Length", 0); b.blockEnd = len > 0 && len < 0x7FFFFFFF ? b.passed + delay + len * RATE / 1000 : 0;
}
static float loud(const std::set<Category *> &l) { float g = 1; for (auto *c : l) { g *= c->mute ? 0 : c->volume * c->base; if (!c->solo) for (auto &o : categories) if (o->solo && o->group == c->group) { g *= o->rest; break; } } return g; }
static bool halted(const Playback &b) { if (b.paused || b.held) return true; for (auto *c : b.cats) if (c->paused) return true; return false; }
static void level(Playback &b) {
    float g = b.q.volume * b.gain * loud(b.cats) * b.fade * b.q.panVolume; Heard h; h.side = sinf(b.q.angle * .0174532925f); const Listener *l = b.q.ear ? b.q.ear : ear;
    if (b.q.pan != 0 && b.q.source && l) { auto &s = *b.q.source; h = hear(l->where, s.where.at, s.near, s.far, LINEAR); if (s.far <= s.near) h.gain = 1; g *= h.gain * s.volume; }
    for (auto &p : b.pieces) if (p.v) { p.v->speed = std::clamp(powf(2, b.q.pitch / 1200), .01f, 16.f); aim(*p.v, g * p.gain, h); }
}
static void finish(Playback &b, int ms) { if (b.state == 3 || b.ending) return; if (b.state == 1 || ms <= 0) { for (auto &p : b.pieces) if (p.v) p.v->stop(240); b.state = 3; return; } b.ending = true; b.step = -b.fade * 1000 / (ms * (float)RATE); }
static void tick(Playback &b, int n) {
    if (b.state == 3) return; bool halt = halted(b); for (auto &p : b.pieces) if (p.v) p.v->paused = halt && b.state != 1;
    if (b.state == 1) {
        bool all = true; for (auto &p : b.pieces) if (p.v && !p.v->ready()) all = false; b.waited += n; if ((!all && b.waited < RATE * 10) || halt) return; if (b.wait > 0) { b.wait -= n; return; }
        b.state = 2; level(b); for (auto &p : b.pieces) if (p.v) { p.v->begin = sound::clock() + std::max<int64_t>(0, p.delay - b.q.start * RATE / 1000); if (p.v->endAt) { int64_t t = p.v->endAt; p.v->endAt = 0; p.v->stop(48, p.v->begin + t); } play(p.v); }
    }
    if (halt) return; b.passed += n; if (b.fadeWait > 0) b.fadeWait -= n; else if (b.step != 0) { b.fade += b.step * n; if (b.step > 0 && b.fade >= 1) { b.fade = 1; b.step = 0; } if (b.step < 0 && b.fade <= 0) { for (auto &p : b.pieces) if (p.v) p.v->stop(1); b.state = 3; return; } }
    if (b.blockEnd && b.passed + RATE / 5 >= b.blockEnd && !b.ending) { int64_t rest = std::max<int64_t>(0, b.blockEnd - b.passed); int k = b.nextBlock >= 0 ? b.nextBlock : b.block + 1; b.nextBlock = -1; b.blockEnd = 0; size_t had = b.pieces.size(); block(b, k, rest); for (size_t i = had; i < b.pieces.size(); i++) if (b.pieces[i].v) { b.pieces[i].v->begin = sound::clock() + b.pieces[i].delay; play(b.pieces[i].v); } }
    level(b); bool more = b.blockEnd > 0; for (auto &p : b.pieces) if (p.v && !p.v->done()) more = true; if (!more) b.state = 3;
}
static void everything(int n) { for (size_t i = 0; i < playbacks.size(); i++) tick(*playbacks[i], n); }
static std::shared_ptr<Playback> playback(uint32_t id) { for (auto &b : playbacks) if (b->id == id) return b; return nullptr; }
static uint32_t start(Player &p, bool held) {
    static bool once = (every(everything), true); (void)once; open(); playbacks.erase(std::remove_if(playbacks.begin(), playbacks.end(), [&](auto &b) { return b->state == 3 && b->id + 256 < lastId; }), playbacks.end());
    for (auto &b : playbacks) if (p.fader && b->by == &p && b->state != 3) { if (p.fadeOutDelay > 0) b->fadeWait = (int64_t)p.fadeOutDelay * RATE / 1000; finish(*b, std::max(1, p.fadeOut)); }
    auto b = std::make_shared<Playback>(); b->id = ++lastId ? lastId : ++lastId; b->by = &p; b->q = p.q; b->held = held; b->paused = p.paused; b->cats = p.q.cats; p.last = b->id; p.stopped = false;
    if (p.hasFile) { b->pieces.push_back({p.file, 1, 0, nullptr}); ready(*b); }
    else if (p.sheet && p.cue >= 0) {
        b->sheet = p.sheet; b->cue = p.cue; Sheet &s = *p.sheet; b->gain = s.volume; int type = s.cues.whole(p.cue, "ReferenceType", 0), i = s.cues.whole(p.cue, "ReferenceIndex", 0); uint32_t len = (uint32_t)s.cues.num(p.cue, "Length", 0); b->length = len == 0xFFFFFFFF ? -1 : len;
        if (int m = most(s, p.cue)) { int n = 0; Playback *old = nullptr; for (auto &x : playbacks) if (x->state != 3 && !x->ending && x->sheet == p.sheet && x->cue == p.cue) { n++; if (!old) old = x.get(); } if (n >= m && old) finish(*old, 0); }
        if (type == 8) { static bool told = false; if (!told) say("cri: a cue with blocks; they play one after another"); told = true; Gathering g{s, b->pieces, b->cats}; int c = s.blockSets.whole(i, "CommandIndex"); if (c != 0xFFFF) b->gain *= heard(g, s.sequenceCommands.blob(c, "Command")); list(g, s.blockSets, i, 9ll << 32 | i, 1, 0, 0); ready(*b); block(*b, p.q.block, 0); }
        else { gather({s, b->pieces, b->cats}, type, i, 1, 0, 0); ready(*b); }
    }
    if (p.fader && p.fadeIn > 0) { b->fade = 0; b->step = 1000.f / (p.fadeIn * (float)RATE); if (p.fadeInOffset > 0) b->wait = (int64_t)p.fadeInOffset * RATE / 1000; } else if (p.q.attack > 0) { b->fade = 0; b->step = 1000.f / (p.q.attack * RATE); }
    if (std::none_of(b->pieces.begin(), b->pieces.end(), [](auto &x) { return x.v != nullptr; }) && !b->blockEnd) b->state = 3;
    playbacks.push_back(b); return b->id;
}
static int64_t time(Playback &b) { if (b.state != 2) return b.state == 1 ? 0 : -1; int64_t t = b.q.start + std::max<int64_t>(0, b.passed - (halted(b) ? 0 : sound::clock() - audible())) * 1000 / RATE; return b.last = std::max(b.last, t); }
static int status(Player &p) {
    if (p.stopped) return 0; bool prep = false, any = false; for (auto &b : playbacks) if (b->by == &p && b->state != 3 && !(b->ending && b->id != p.last)) { any = true; if (b->state == 1) prep = true; else return 2; } return prep ? 1 : any ? 2 : 3;
}
static std::shared_ptr<Sheet> withCue(void *h, const char *name, int id, int &cue) { if (h) { auto s = sheet(h); if (s) cue = name ? s->byName(name) : s->byId(id); return s; } for (auto &[k, s] : sheets) { cue = name ? s->byName(name) : s->byId(id); if (cue >= 0) return s; } return nullptr; }
static void *opened(Bytes b, const std::string &awb, const std::string &from) {
    auto s = std::make_shared<Sheet>(); if (!b || !s->open(b, awb)) { say("cri: %s is no cue sheet", from.c_str()); return nullptr; } say("cri: %s, %d cues, %d sounds, %zu wave banks", from.c_str(), s->cues.count, s->waves.count, s->outside.size() + !s->inside.parts.empty()); void *h = s.get(); sheets[h] = s; return h;
}
static void *fromFile(const char *path, const char *awb) { std::string p = found(path ? path : ""); auto b = std::make_shared<std::vector<uint8_t>>(); if (p.empty() || !load(p, *b)) { say("cri: no cue sheet %s", path ? path : "?"); return nullptr; } return opened(b, awb ? awb : "", p); }
static void *fromData(const void *d, int n, const char *awb) { if (!d || n < 32) return nullptr; return opened(std::make_shared<std::vector<uint8_t>>((const uint8_t *)d, (const uint8_t *)d + n), awb ? awb : "", "a cue sheet from memory"); }
static bool project(Bytes b) {
    acfBytes = b; acf = Utf({b->data(), b->size()}); if (!acf.ok) return false; Utf t = acf.table("CategoryTable"), n = acf.table("CategoryNameTable"), c = acf.table("CommandTable");
    for (int i = 0; i < n.count; i++) { std::string name = n.str(i, "Name"); int k = n.whole(i, "Index"); if (k >= t.count) continue; auto *x = category(name.c_str()); x->id = (uint32_t)t.num(k, "Id", 0); x->group = t.whole(k, "GroupIndex", 0); int q = t.whole(k, "CommandIndex"); if (q != 0xFFFF && c.ok) x->base = volumeIn(c.blob(q, "Command")); }
    say("cri: project %s with %d categories", acf.str(0, "Name").c_str(), n.count); return true;
}
/// The part of a cue's description that all versions share; the rest stays 0.
struct CueInfo { int id, type; const char *name, *data; int64_t length; uint16_t categories[16]; int16_t limits; uint16_t blocks; };
static int32_t cueInfo(Sheet &s, int i, CueInfo *o) {
    if (i < 0 || i >= s.cues.count || !o) return 0; memset(o, 0, 68); for (auto &c : o->categories) c = 0xFFFF; o->id = s.cues.whole(i, "CueId", 0); o->name = s.cueNames[i].c_str(); o->data = ""; uint32_t len = (uint32_t)s.cues.num(i, "Length", 0); o->length = len == 0xFFFFFFFF ? -1 : len; int r = s.cues.whole(i, "ReferenceIndex", 0), t = s.cues.whole(i, "ReferenceType", 0);
    if (t == 3) o->type = s.sequences.whole(r, "Type", 0); if (t == 2) o->type = s.synths.whole(r, "Type", 0); o->limits = (int16_t)(most(s, i) ? most(s, i) : -1); if (t == 8) o->blocks = (uint16_t)(s.blockSets.blob(r, "BlockIndex").n / 2);
    std::vector<Piece> none; std::set<Category *> cats; if (t == 3) { Gathering g{s, none, cats}; int c = s.sequences.whole(r, "CommandIndex"); if (c != 0xFFFF) heard(g, s.sequenceCommands.blob(c, "Command")); } int k = 0; for (auto *c : cats) if (k < 16) { for (size_t j = 0; j < categories.size(); j++) if (categories[j].get() == c) o->categories[k++] = (uint16_t)j; } return 1;
}
struct WaveInfo { int id; uint32_t format; int rate, channels; int64_t frames; int stream; };
static int32_t waveInfo(Sheet &s, int cue, WaveInfo *o) {
    if (cue < 0 || !o) return 0; auto turns = s.turns; std::vector<Piece> l; std::set<Category *> c; gather({s, l, c}, s.cues.whole(cue, "ReferenceType", 0), s.cues.whole(cue, "ReferenceIndex", 0), 1, 0, 0); s.turns = turns; Facts f; if (l.empty() || !facts(l[0].file, f)) return 0;
    *o = {0, l[0].file.kind == ".adx" ? 1u : 3u, f.rate, f.channels, f.frames, !l[0].file.memory}; return 1;
}
}
#define P(p, h) Lock g_(sound::lock); auto *p = alive<Player>(h); if (!p) return
#define SET(name, args, what) FN void criAtomExPlayer_##name args { P(p, h); what; }

// ---- setting up --------------------------------------------------------------------------------------------------------------------------
FN void criAtomUnity_Initialize() { sound::open(); } FN void criWareUnity_Initialize() { } FN int32_t criAtomUnity_IsInitialized() { return 1; } FN int32_t criFsUnity_IsInitialized() { return 1; }
FN void criAtomUnity_Finalize() { Lock g(sound::lock); playbacks.clear(); sheets.clear(); }
FN void criAtomUnity_Pause(int32_t on) { pause(on != 0); } FN int32_t criAtomUnity_GetAsrOutputSamplingRate() { return RATE; } FN int32_t criAtomUnity_GetAsrOutputChannels() { return 2; }
FN void criWareUnity_SetDecryptionKey(uint64_t key, const char *, int32_t, int32_t) { Lock g(sound::lock); theKey = key; }
FN int32_t criAtomEx_RegisterAcfFile(void *, const char *path, void *, int32_t) { Lock g(sound::lock); std::string p = found(path ? path : ""); auto b = std::make_shared<std::vector<uint8_t>>(); if (p.empty() || !load(p, *b)) { say("cri: no %s", path ? path : "?"); return 0; } return project(b); }
FN int32_t criAtomEx_RegisterAcfData(const uint8_t *d, int32_t n, void *, int32_t) { Lock g(sound::lock); return d && n > 32 ? project(std::make_shared<std::vector<uint8_t>>(d, d + n)) : 0; }
FN int32_t criAtomExAcf_GetNumCategories() { Lock g(sound::lock); return acf.ok ? acf.table("CategoryNameTable").count : 0; }

// ---- cue sheets ----------------------------------------------------------------------------------------------------------------------------
FN void *criAtomExAcb_LoadAcbFile(void *, const char *path, void *, const char *awb, void *, int32_t) { Lock g(sound::lock); return fromFile(path, awb); }
FN void *criAtomExAcb_LoadAcbData(const uint8_t *d, int32_t n, void *, const char *awb, void *, int32_t) { Lock g(sound::lock); return fromData(d, n, awb); }
FN void criAtomExAcb_Release(void *h) { Lock g(sound::lock); auto s = sheet(h); if (!s) return; for (auto &b : playbacks) if (b->sheet == s) finish(*b, 0); sheets.erase(h); }
FN int32_t criAtomExAcb_IsReadyToRelease(void *) { return 1; }
FN void criAtomExAcb_AttachAwbFile(void *h, void *, const char *path, const char *name, void *, int32_t) { Lock g(sound::lock); if (auto s = sheet(h)) s->attach(path ? path : "", name && *name ? name : "awb"); }
FN void criAtomExAcb_DetachAwbFile(void *h, const char *name) { Lock g(sound::lock); if (auto s = sheet(h)) s->outside.erase(std::remove_if(s->outside.begin(), s->outside.end(), [&](auto &a) { return name && a.name == name; }), s->outside.end()); }
FN int32_t criAtomExAcb_IsAttachedAwbFile(void *h, const char *name) { Lock g(sound::lock); if (auto s = sheet(h)) for (auto &a : s->outside) if (name && a.name == name) return 1; return 0; }
FN int32_t criAtomExAcb_ExistsId(void *h, int32_t id) { Lock g(sound::lock); auto s = sheet(h); return s && s->byId(id) >= 0; }
FN int32_t criAtomExAcb_ExistsName(void *h, const char *n) { Lock g(sound::lock); auto s = sheet(h); return s && s->byName(n) >= 0; }
FN int32_t criAtomExAcb_GetNumCues(void *h) { Lock g(sound::lock); auto s = sheet(h); return s ? s->cues.count : 0; }
FN int32_t criAtomExAcb_GetCueInfoByIndex(void *h, int32_t i, CueInfo *o) { Lock g(sound::lock); auto s = sheet(h); return s ? cueInfo(*s, i, o) : 0; }
FN int32_t criAtomExAcb_GetCueInfoByName(void *h, const char *n, CueInfo *o) { Lock g(sound::lock); auto s = sheet(h); return s ? cueInfo(*s, s->byName(n), o) : 0; }
FN int32_t criAtomExAcb_GetCueInfoById(void *h, int32_t id, CueInfo *o) { Lock g(sound::lock); auto s = sheet(h); return s ? cueInfo(*s, s->byId(id), o) : 0; }
FN int32_t criAtomExAcb_GetWaveformInfoByName(void *h, const char *n, WaveInfo *o) { Lock g(sound::lock); auto s = sheet(h); return s ? waveInfo(*s, s->byName(n), o) : 0; }
FN int32_t criAtomExAcb_GetWaveformInfoById(void *h, int32_t id, WaveInfo *o) { Lock g(sound::lock); auto s = sheet(h); return s ? waveInfo(*s, s->byId(id), o) : 0; }
static int32_t playing(Sheet *s, int cue) { int n = 0; for (auto &b : playbacks) n += b->state != 3 && b->sheet.get() == s && b->cue == cue; return cue < 0 ? 0 : n; }
FN int32_t criAtomExAcb_GetNumCuePlayingCountByName(void *h, const char *n) { Lock g(sound::lock); auto s = sheet(h); return s ? playing(s.get(), s->byName(n)) : 0; }
FN int32_t criAtomExAcb_GetNumCuePlayingCountById(void *h, int32_t id) { Lock g(sound::lock); auto s = sheet(h); return s ? playing(s.get(), s->byId(id)) : 0; }
FN void criAtomExAcb_ResetCueTypeStateByName(void *h, const char *) { Lock g(sound::lock); if (auto s = sheet(h)) s->turns.clear(); } FN void criAtomExAcb_ResetCueTypeStateById(void *h, int32_t) { Lock g(sound::lock); if (auto s = sheet(h)) s->turns.clear(); }
FN void *criAtomExAcbLoader_Create(void *) { Lock g(sound::lock); return born(new Loader); } FN void criAtomExAcbLoader_Destroy(void *h) { Lock g(sound::lock); if (auto *l = alive<Loader>(h)) { living.erase(l); delete l; } }
static int32_t loaded(void *h, void *s) { auto *l = alive<Loader>(h); if (!l) return 0; l->sheet = sheet(s); l->status = s ? 2 : 3; return s != nullptr; }
FN int32_t criAtomExAcbLoader_LoadAcbFileAsync(void *h, void *, const char *path, void *, const char *awb) { Lock g(sound::lock); return loaded(h, fromFile(path, awb)); }
FN int32_t criAtomExAcbLoader_LoadAcbDataAsync(void *h, const uint8_t *d, int32_t n, void *, const char *awb) { Lock g(sound::lock); return loaded(h, fromData(d, n, awb)); }
FN int32_t criAtomExAcbLoader_GetStatus(void *h) { Lock g(sound::lock); auto *l = alive<Loader>(h); return l ? l->status : 3; } FN void criAtomExAcbLoader_WaitForCompletion(void *) { }
FN void *criAtomExAcbLoader_MoveAcbHandle(void *h) { Lock g(sound::lock); auto *l = alive<Loader>(h); if (!l) return nullptr; void *s = l->sheet.get(); l->sheet = nullptr; l->status = 0; return s; }

// ---- players -----------------------------------------------------------------------------------------------------------------------------------
FN void *criAtomExPlayer_Create(void *, void *, int32_t) { Lock g(sound::lock); return born(new Player); }
FN void criAtomExPlayer_Destroy(void *h) { P(p, h); for (auto &b : playbacks) if (b->by == p) { finish(*b, 0); b->by = nullptr; } living.erase(p); delete p; }
SET(SetCueName, (void *h, void *acb, const char *n), p->hasFile = false; p->sheet = withCue(acb, n ? n : "", 0, p->cue); if (!p->sheet || p->cue < 0) say("cri: no cue %s", n ? n : "?"))
SET(SetCueId, (void *h, void *acb, int32_t id), p->hasFile = false; p->sheet = withCue(acb, nullptr, id, p->cue)) SET(SetCueIndex, (void *h, void *acb, int32_t i), p->hasFile = false; p->sheet = sheet(acb); p->cue = i)
static std::string ending(const File &f) { std::vector<uint8_t> h; if (f.memory) h.assign(f.memory->begin(), f.memory->begin() + std::min<size_t>(4, f.memory->size())); else load(f.path, h, 0, 4); return h.size() == 4 && h[0] == 0x80 && h[1] == 0 ? ".adx" : ".hca"; }
SET(SetFile, (void *h, void *, const char *path), File f; f.path = found(path ? path : ""); f.key = theKey; p->hasFile = !f.path.empty(); if (!p->hasFile) { say("cri: no sound %s", path ? path : "?"); return; } f.size = length(f.path); f.kind = ending(f); p->file = f)
SET(SetData, (void *h, const uint8_t *d, int32_t n), File f; if (!d || n < 16) return; f.memory = std::make_shared<std::vector<uint8_t>>(d, d + n); f.size = n; f.key = theKey; f.kind = ending(f); p->file = f; p->hasFile = true)
FN uint32_t criAtomExPlayer_Start(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); return p ? start(*p, false) : 0xFFFFFFFF; } FN uint32_t criAtomExPlayer_Prepare(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); return p ? start(*p, true) : 0xFFFFFFFF; }
FN int32_t criAtomExPlayer_StartAsync(void *h, uint32_t *id) { uint32_t i = criAtomExPlayer_Start(h); if (id) *id = i; return i != 0xFFFFFFFF; } FN int32_t criAtomExPlayer_IsReadyToStartAsync(void *) { return 1; }
FN uint32_t criAtomExPlayer_GetLastPlaybackId(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); return p && p->last ? p->last : 0xFFFFFFFF; }
SET(Stop, (void *h), for (auto &b : playbacks) if (b->by == p) finish(*b, (int)std::max(b->q.release, p->fader ? (float)p->fadeOut : 0.f)); p->stopped = true) SET(StopWithoutReleaseTime, (void *h), for (auto &b : playbacks) if (b->by == p) finish(*b, 0); p->stopped = true) FN void criAtomExPlayer_StopAsync(void *h) { criAtomExPlayer_Stop(h); }
SET(Pause, (void *h, int32_t on), p->paused = on != 0; for (auto &b : playbacks) if (b->by == p) b->paused = on != 0)
SET(Resume, (void *h, int32_t mode), if (mode != 2) p->paused = false; for (auto &b : playbacks) if (b->by == p) { if (mode != 2) b->paused = false; if (mode != 1) b->held = false; })
FN int32_t criAtomExPlayer_IsPaused(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); if (!p) return 0; bool any = false; for (auto &b : playbacks) if (b->by == p && b->state != 3) { any = true; if (!b->paused && !b->held) return 0; } return any ? 1 : p->paused; }
FN int32_t criAtomExPlayer_GetStatus(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); return p ? status(*p) : 0; }
FN int64_t criAtomExPlayer_GetTime(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); if (!p) return -1; auto b = playback(p->last); return b ? time(*b) : -1; }
SET(SetVolume, (void *h, float v), p->q.volume = std::max(0.f, v)) SET(SetPitch, (void *h, float c), p->q.pitch = c) SET(SetPan3dAngle, (void *h, float a), p->q.angle = a) SET(SetPan3dVolume, (void *h, float v), p->q.panVolume = v) SET(SetPanType, (void *h, int32_t t), p->q.pan = t)
SET(SetStartTime, (void *h, int64_t ms), p->q.start = std::max<int64_t>(0, ms)) SET(SetStartTimeMicro, (void *h, int64_t us), p->q.start = std::max<int64_t>(0, us / 1000)) SET(LimitLoopCount, (void *h, int32_t n), p->q.loops = n) SET(SetFirstBlockIndex, (void *h, int32_t i), p->q.block = std::max(0, i))
SET(SetEnvelopeAttackTime, (void *h, float ms), p->q.attack = ms) SET(SetEnvelopeReleaseTime, (void *h, float ms), p->q.release = ms) SET(Set3dSourceHn, (void *h, void *s), p->q.source = alive<Emitter>(s)) SET(Set3dListenerHn, (void *h, void *s), p->q.ear = alive<Listener>(s))
SET(SetCategoryById, (void *h, uint32_t id), p->q.cats.insert(category((int64_t)id))) SET(SetCategoryByName, (void *h, const char *n), p->q.cats.insert(category(n))) SET(UnsetCategory, (void *h), p->q.cats.clear())
SET(AttachFader, (void *h, void *, void *, int32_t), p->fader = true) SET(DetachFader, (void *h), p->fader = false) SET(SetFadeInTime, (void *h, int32_t ms), p->fadeIn = ms) SET(SetFadeOutTime, (void *h, int32_t ms), p->fadeOut = ms) SET(SetFadeInStartOffset, (void *h, int32_t ms), p->fadeInOffset = ms) SET(SetFadeOutEndDelay, (void *h, int32_t ms), p->fadeOutDelay = ms) SET(ResetFaderParameters, (void *h), p->fadeIn = p->fadeOut = p->fadeInOffset = p->fadeOutDelay = 0)
FN int32_t criAtomExPlayer_IsFading(void *h) { Lock g(sound::lock); auto *p = alive<Player>(h); if (p) for (auto &b : playbacks) if (b->by == p && b->state == 2 && b->step != 0) return 1; return 0; }
SET(ResetParameters, (void *h), Emitter *s = p->q.source; Listener *e = p->q.ear; p->q = Setup(); p->q.source = s; p->q.ear = e)
static void renew(Playback &b, Player &p) { int64_t start = b.q.start; int loops = b.q.loops; for (auto *c : b.q.cats) b.cats.erase(c); b.q = p.q; b.q.start = start; b.q.loops = loops; for (auto *c : b.q.cats) b.cats.insert(c); }
SET(Update, (void *h, uint32_t id), if (auto b = playback(id)) if (b->by == p) renew(*b, *p)) SET(UpdateAll, (void *h), for (auto &b : playbacks) if (b->by == p && b->state != 3) renew(*b, *p))
FN float criAtomExPlayer_GetParameterFloat32(void *h, int32_t id) { Lock g(sound::lock); auto *p = alive<Player>(h); return !p ? 0 : id == 0 ? p->q.volume : id == 1 ? p->q.pitch : 0; }

// ---- one start of a player -------------------------------------------------------------------------------------------------------------------------
FN int32_t criAtomExPlayback_GetStatus(uint32_t id) { Lock g(sound::lock); auto b = playback(id); return b ? b->state : 3; }
FN int64_t criAtomExPlayback_GetTime(uint32_t id) { Lock g(sound::lock); auto b = playback(id); return b ? time(*b) : -1; } FN int64_t criAtomExPlayback_GetTimeSyncedWithAudio(uint32_t id) { return criAtomExPlayback_GetTime(id); } FN int64_t criAtomExPlayback_GetTimeSyncedWithAudioMicro(uint32_t id) { int64_t t = criAtomExPlayback_GetTime(id); return t < 0 ? t : t * 1000; } FN int64_t criAtomExPlayback_GetSequencePosition(uint32_t id) { return criAtomExPlayback_GetTime(id); }
FN int32_t criAtomExPlayback_GetNumPlayedSamples(uint32_t id, int64_t *n, int32_t *rate) { Lock g(sound::lock); auto b = playback(id); if (b) for (auto &p : b->pieces) if (p.v && b->state == 2) { int r = p.v->about().rate; *n = std::max<int64_t>(0, time(*b)) * r / 1000; *rate = r; return 1; } return 0; }
FN int32_t criAtomExPlayback_IsPaused(uint32_t id) { Lock g(sound::lock); auto b = playback(id); return b && (b->paused || b->held); }
FN void criAtomExPlayback_Pause(uint32_t id, int32_t on) { Lock g(sound::lock); if (auto b = playback(id)) { b->paused = on != 0; if (!on) b->held = false; } }
FN void criAtomExPlayback_Resume(uint32_t id, int32_t mode) { Lock g(sound::lock); if (auto b = playback(id)) { if (mode != 2) b->paused = false; if (mode != 1) b->held = false; } }
FN void criAtomExPlayback_Stop(uint32_t id) { Lock g(sound::lock); if (auto b = playback(id)) finish(*b, (int)std::max(b->q.release, b->by && b->by->fader ? (float)b->by->fadeOut : 0.f)); } FN void criAtomExPlayback_StopWithoutReleaseTime(uint32_t id) { Lock g(sound::lock); if (auto b = playback(id)) finish(*b, 0); }
FN int32_t criAtomExPlayback_GetCurrentBlockIndex(uint32_t id) { Lock g(sound::lock); auto b = playback(id); return b && b->state == 2 ? b->block : -1; } FN void criAtomExPlayback_SetNextBlockIndex(uint32_t id, int32_t i) { Lock g(sound::lock); if (auto b = playback(id)) b->nextBlock = i; }
struct FormatInfo { int32_t format, rate; int64_t frames, loop, loopLength; int32_t channels; uint32_t zero; };
FN int32_t criAtomExPlayback_GetFormatInfo(uint32_t id, FormatInfo *o) { Lock g(sound::lock); auto b = playback(id); if (b && o) for (auto &p : b->pieces) if (p.v) { auto &f = p.v->about(); *o = {p.file.kind == ".adx" ? 1 : 3, f.rate, f.frames, f.loops ? f.loopStart : 0, f.loops ? f.loopEnd - f.loopStart : 0, f.channels, 0}; return 1; } return 0; }

// ---- categories --------------------------------------------------------------------------------------------------------------------------------------
#define BOTH(name, more, call, what) FN void criAtomExCategory_##name##ById(int32_t id more) { Lock g(sound::lock); auto *c = category((int64_t)id); what; } FN void criAtomExCategory_##name##ByName(const char *n more) { Lock g(sound::lock); auto *c = category(n); what; }
#define ASK(type, name, what) FN type criAtomExCategory_##name##ById(int32_t id) { Lock g(sound::lock); auto *c = category((int64_t)id); return what; } FN type criAtomExCategory_##name##ByName(const char *n) { Lock g(sound::lock); auto *c = category(n); return what; }
#define COMMA ,
BOTH(SetVolume, COMMA float v, , c->volume = std::max(0.f, v)) BOTH(Mute, COMMA int32_t on, , c->mute = on != 0) BOTH(Pause, COMMA int32_t on, , c->paused = on != 0) BOTH(Solo, COMMA int32_t on COMMA float rest, , c->solo = on != 0; c->rest = rest)
BOTH(Stop, , , for (auto &b : playbacks) if (b->cats.count(c)) finish(*b, (int)b->q.release)) BOTH(StopWithoutReleaseTime, , , for (auto &b : playbacks) if (b->cats.count(c)) finish(*b, 0))
ASK(float, GetVolume, c->volume) ASK(float, GetTotalVolume, c->mute ? 0 : c->volume * c->base) ASK(int32_t, IsMuted, c->mute) ASK(int32_t, IsPaused, c->paused) ASK(int32_t, IsSoloed, c->solo)
static int32_t inCategory(Category *c) { int n = 0; for (auto &b : playbacks) n += b->state != 3 && b->cats.count(c); return n; } ASK(int32_t, GetNumCuePlayingCount, inCategory(c))

// ---- where things are ----------------------------------------------------------------------------------------------------------------------------------
#define S3(p, h) Lock g_(sound::lock); auto *p = alive<Emitter>(h); if (!p) return
#define L3(p, h) Lock g_(sound::lock); auto *p = alive<Listener>(h); if (!p) return
FN void *criAtomEx3dSource_Create(void *, void *, int32_t) { Lock g(sound::lock); return born(new Emitter); } FN int32_t criAtomEx3dSource_IsDestroyable(void *) { return 1; } FN int32_t criAtomEx3dListener_IsDestroyable(void *) { return 1; }
FN void criAtomEx3dSource_Destroy(void *h) { S3(s, h); for (auto &b : playbacks) if (b->q.source == s) b->q.source = nullptr; living.erase(s); }   // the few bytes stay: a player may still point at them
FN void criAtomEx3dSource_SetPosition(void *h, const Vec *v) { S3(s, h); s->where.at = *v; } FN void criAtomEx3dSource_SetVolume(void *h, float v) { S3(s, h); s->volume = v; } FN void criAtomEx3dSource_SetMinMaxDistance(void *h, float a, float b) { S3(s, h); s->near = a; s->far = b; } FN void criAtomEx3dSource_SetMinMaxAttenuationDistance(void *h, float a, float b) { S3(s, h); s->near = a; s->far = b; }
FN void *criAtomEx3dListener_Create(void *, void *, int32_t) { Lock g(sound::lock); auto *l = born(new Listener); if (!ear) ear = l; return l; }
FN void criAtomEx3dListener_Destroy(void *h) { L3(l, h); if (ear == l) ear = nullptr; for (auto &b : playbacks) if (b->q.ear == l) b->q.ear = nullptr; living.erase(l); }
FN void criAtomEx3dListener_SetPosition(void *h, const Vec *v) { L3(l, h); l->where.at = *v; ear = l; } FN void criAtomEx3dListener_SetOrientation(void *h, const Vec *front, const Vec *top) { L3(l, h); l->where.ahead = *front; l->where.up = *top; }
