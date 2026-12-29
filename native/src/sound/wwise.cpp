// wwise.cpp : answers to the functions a game calls in Wwise's sound engine (AkSoundEngine) and plays its sound banks on the mixer.
// Written from the public function names and from what is in the files; how those are laid out was learned from wwiser (ISC licence).
// Left out: effects and reverb, low-pass, walls and rooms, modulators, MIDI, sounds of other plug-ins, Opus files, and microphones.
#include "space.h"
#include "wwbank.h"
#include <cstdlib>
#include <deque>
#include <functional>
#include <set>
#include <unordered_set>
#define FN extern "C" __attribute__((visibility("default")))
namespace {
using namespace sound; using ww::Node; using ww::ease; using Id = uint32_t; using Lock = std::lock_guard<std::recursive_mutex>; using N = std::shared_ptr<Node>;
constexpr uint64_t NOBODY = ~0ull; constexpr int AHEAD = RATE * 2;
static int64_t frames(double ms) { return (int64_t)llround(ms * RATE / 1000); }
static float chance() { return (float)(rand() / (RAND_MAX + 1.0)); } static float between(float a, float b) { return a + (b - a) * chance(); }
/// Something that goes from one value to another in a while.
struct Glide {
    float a = 0, b = 0; int64_t at = 0, len = 0; uint32_t how = 4;
    float now(int64_t t) const { return t >= at + len ? b : t <= at ? a : ease((float)(t - at) / len, a, b, how); }
    void go(float to, int64_t frames, uint32_t h, int64_t t) { a = now(t); b = to; at = t; len = std::max<int64_t>(0, frames); how = h; }
};

// ---- banks --------------------------------------------------------------------------------------------------------------------------
struct Loaded { ww::Bank b; Id id = 0; std::string name; int uses = 1; std::unordered_map<Id, File> media; };
static std::vector<std::shared_ptr<Loaded>> banks; static std::unordered_map<Id, N> nodes; static std::unordered_map<Id, File> media, packed, packedBanks; static std::vector<std::string> folders; static std::string language;
static std::map<Id, float> defaults; static std::map<Id, int> builtIn; static std::map<Id, int> stateTimes; static std::map<std::pair<Id, uint64_t>, int> stateChanges; static std::map<Id, ww::Bank::Mapped> mapped; static std::vector<N> ducking;
static N node(Id id) { auto it = nodes.find(id); return it == nodes.end() ? nullptr : it->second; }
/// A file of the game's: in the folders it named, those of the chosen language too.
static std::string file(const std::string &name) {
    if (!name.empty() && (name[0] == '/' || name.compare(0, 7, "file://") == 0)) return found(name);
    for (auto it = folders.rbegin(); it != folders.rend(); ++it) for (int own = 1; own >= 0; own--) { if (own && language.empty()) continue; auto p = found(*it + "/" + (own ? language + "/" : "") + name); if (!p.empty()) return p; }
    return found(name);
}
static bool source(const ww::Media &m, File &f) {
    if (m.stream) {
        auto it = packed.find(m.id); if (it != packed.end()) { f = it->second; return true; } static std::unordered_map<Id, std::string> where; auto &p = where[m.id]; if (p.empty()) p = file(std::to_string(m.id) + ".wem");
        if (!p.empty()) { f = File(); f.path = p; f.size = length(p); f.kind = ".wem"; return true; }
    }
    auto it = media.find(m.id); if (it == media.end()) return false; f = it->second; return true;
}
static void collect() {   // what all banks in use say together
    nodes.clear(); media.clear(); ducking.clear(); for (auto &l : banks) { for (auto &n : l->b.nodes) nodes[n.first] = n.second; for (auto &m : l->media) media[m.first] = m.second; }
    for (auto &n : nodes) if (!n.second->ducks.empty()) ducking.push_back(n.second);
}
static int take(const File &f, const std::string &name, Id *id) {
    auto l = std::make_shared<Loaded>(); l->name = name; int64_t size = f.memory ? (int64_t)f.memory->size() : f.size;
    if (!l->b.open([&](int64_t at, int64_t n, std::vector<uint8_t> &out) { if (at < 0 || n < 0 || at + n > size) return false; if (!f.memory) return load(f.path, out, f.at + at, n) && (int64_t)out.size() == n; out.assign(f.memory->begin() + f.at + at, f.memory->begin() + f.at + at + n); return true; }, size)) { say("wwise: bank %s is of version %u, which can't be read", name.c_str(), l->b.version); return 2; }
    l->id = l->b.id; if (id) *id = l->id; for (auto &o : banks) if (o->id == l->id && o->b.language == l->b.language) { o->uses++; return 1; }
    for (auto &m : l->b.media) { File x = f; x.at = f.at + m.second.first; x.size = m.second.second; x.kind = ".wem"; l->media[m.first] = x; }
    for (auto &p : l->b.params) defaults[p.first] = p.second; for (auto &p : l->b.builtIn) builtIn[p.first] = p.second; for (auto &s : l->b.stateTimes) stateTimes[s.first] = s.second; for (auto &s : l->b.stateChanges) stateChanges[s.first] = s.second; for (auto &m : l->b.mapped) mapped[m.first] = m.second;
    say("wwise: bank %s, version %u, %zu objects, %zu sounds inside%s", name.c_str(), l->b.version, l->b.nodes.size(), l->media.size(), l->b.misread ? ", some not understood" : ""); banks.push_back(l); collect(); return 1;
}
static int bank(std::string name, Id *id) {
    std::string plain = name; if (plain.size() > 4 && !strcasecmp(plain.c_str() + plain.size() - 4, ".bnk")) plain.resize(plain.size() - 4); size_t slash = plain.find_last_of("/\\"); Id number = ww::hash(plain.c_str() + (slash == std::string::npos ? 0 : slash + 1)); if (id) *id = number;
    if (auto it = packedBanks.find(number); it != packedBanks.end()) return take(it->second, plain, id); auto p = file(plain + ".bnk"); if (p.empty()) { say("wwise: there is no bank %s", plain.c_str()); return 66; }
    File f; f.path = p; f.size = length(p); return take(f, plain, id);
}
/// A package (.pck) of banks and sounds: lists of numbers, places and lengths, for each language its own.
static int package(const std::string &name) {
    std::string p = file(name); if (p.empty()) p = file(name + ".pck"); std::vector<uint8_t> h; if (p.empty() || !load(p, h, 0, 28) || h.size() < 28 || memcmp(h.data(), "AKPK", 4)) return 66; auto at = [&](size_t o) { uint32_t x = 0; if (o + 4 <= h.size()) memcpy(&x, &h[o], 4); return x; };
    uint32_t all = at(4) + 8; size_t part[4] = {at(12), at(16), at(20), all >= 28 + (uint64_t)at(12) + at(16) + at(20) ? at(24) : 0}; if (!load(p, h, 0, all) || h.size() < 28) return 2;
    size_t o = 28; std::map<Id, std::string> speech; uint32_t n = std::min<uint32_t>(at(o), 256); for (uint32_t i = 0; i < n; i++) { std::string s; for (size_t q = o + at(o + 4 + i * 8); q < h.size() && h[q]; q += q + 1 < h.size() && !h[q + 1] ? 2 : 1) s += (char)h[q]; speech[at(o + 8 + i * 8)] = s; } o += part[0];
    size_t got = 0; for (int k = 0; k < 2; o += part[k + 1], k++) { n = at(o); for (uint32_t i = 0; i < n && o + 4 + (i + 1) * 20ull <= h.size(); i++) { size_t e = o + 4 + i * 20; File f; f.path = p; f.size = at(e + 8); f.at = (int64_t)at(e + 12) * std::max(1u, at(e + 4)); f.kind = ".wem"; Id tongue = at(e + 16); auto &l = speech[tongue]; if (tongue && !l.empty() && strcasecmp(l.c_str(), "sfx") && strcasecmp(l.c_str(), language.c_str())) continue; (k ? packed : packedBanks)[at(e)] = f; got++; } }
    say("wwise: package %s with %zu files", name.c_str(), got); return 1;
}

// ---- the game's things, switches, states and parameters ----------------------------------------------------------------------------------
struct Thing { uint64_t id = NOBODY; Place at; std::vector<Place> more; bool placed = false; std::map<Id, Id> switches; std::map<Id, Glide> params; std::vector<uint64_t> ears; bool ownEars = false; float gain = 1, scale = 1; };
using T = std::shared_ptr<Thing>; static std::unordered_map<uint64_t, T> things; static std::map<Id, Glide> params; static std::vector<uint64_t> ears;
struct StateNow { Id from = 0, to = 0; Glide g{1, 1}; }; static std::map<Id, StateNow> states;
struct Changed { Glide db, cents, mute{1, 1}; }; static std::map<std::pair<Id, uint64_t>, Changed> changes;   // by actions, for one thing or for all
static T thing(uint64_t id) { auto &t = things[id]; if (!t) { t = std::make_shared<Thing>(); t->id = id; } return t; }
static const Place *ear(const Thing &t) { for (auto id : t.ownEars ? t.ears : ears) if (auto it = things.find(id); it != things.end() && it->second->placed) return &it->second->at; return nullptr; }
struct Play;
static float param(Id id, const Thing &t, const Play *p, int64_t now);
static void setState(Id group, Id to, int64_t now) { auto &s = states[group]; if (s.to == to) return; int time = 0; if (auto it = stateChanges.find({group, (uint64_t)s.to << 32 | to}); it != stateChanges.end()) time = it->second; else if (auto j = stateTimes.find(group); j != stateTimes.end()) time = j->second; s.from = s.to; s.to = to; s.g = {0, 1, now, frames(time), 4}; }
static Id chosen(ww::Sync by, const Thing &t, const Play *p, int64_t now) {
    if (by.state) { auto it = states.find(by.group); return it == states.end() ? 0 : it->second.to; }
    if (auto m = mapped.find(by.group); m != mapped.end() && !m->second.steps.empty()) { float x = param(m->second.param, t, p, now); Id v = m->second.steps[0].second; for (auto &s : m->second.steps) if (s.first <= x) v = s.second; return v; }
    if (auto it = t.switches.find(by.group); it != t.switches.end()) return it->second; auto all = things.find(NOBODY); if (all != things.end()) if (auto it = all->second->switches.find(by.group); it != all->second->switches.end()) return it->second; return 0;
}

// ---- what is played -------------------------------------------------------------------------------------------------------------------
struct Act;
struct Play { Id id = 0, event = 0; T who; uint32_t flags = 0; int64_t cookie = 0; bool wants = false, told = false; std::vector<std::shared_ptr<Act>> acts; struct Later { int64_t at; N action; }; std::vector<Later> later; std::map<Id, Glide> params; };
using P = std::shared_ptr<Play>; static std::map<Id, P> plays; static Id lastPlay = 0;
static float param(Id id, const Thing &t, const Play *p, int64_t now) {
    if (p) if (auto it = p->params.find(id); it != p->params.end()) return it->second.now(now);
    if (auto it = builtIn.find(id); it != builtIn.end() && it->second == 1) { auto *e = ear(t); if (!e) return 0; Vec d = t.at.at - e->at; return sqrtf(dot(d, d)); }
    if (auto it = t.params.find(id); it != t.params.end()) return it->second.now(now); if (auto it = params.find(id); it != params.end()) return it->second.now(now); auto it = defaults.find(id); return it == defaults.end() ? 0 : it->second;
}

/// Everything above a sound: what it lies in, and the buses it goes through.
struct Chain { std::vector<N> up, buses; N place, falloff; bool has(Id id) const { for (auto &n : up) if (n->id == id) return true; for (auto &b : buses) if (b->id == id) return true; return false; } };
static Chain chain(N n) {
    Chain c; Id bus = 0; for (int i = 0; n && i < 64; i++) { c.up.push_back(n); if (!bus && n->bus) bus = n->bus; if (!c.place && n->ownPlace) c.place = n; n = n->parent ? node(n->parent) : nullptr; } if (!c.place && !c.up.empty()) c.place = c.up.back();
    for (int i = 0; bus && i < 32; i++) { auto b = node(bus); if (!b || b->kind != ww::BUS) break; c.buses.push_back(b); bus = b->parent; } if (c.place && c.place->falloff) c.falloff = node(c.place->falloff); return c;
}
struct Sum { float db = 0, cents = 0, speed = 1; void add(ww::Prop p, float v) { switch (p) { case ww::VOLUME: case ww::GAIN: case ww::BUS_VOLUME: case ww::OUT_VOLUME: db += v; break; case ww::PITCH: cents += v; break; case ww::SPEED: speed *= v; break; default: break; } } };
struct Ducked { Glide level; bool on = false; float volume = 0; }; static std::map<std::pair<Id, Id>, Ducked> ducks; static std::set<Id> sounding;   // [who is turned down, by whom]
static void weigh(const Node &n, const Thing &t, const Play *p, int64_t now, Sum &s, bool bus) {
    for (auto &v : n.values) s.add(v.what, ww::fraction(v.raw)); for (auto &r : n.rtpcs) if (r.type == 0) s.add(r.what, r.curve(param(r.id, t, p, now)));
    for (auto &g : n.states) { auto it = states.find(g.group); if (it == states.end()) continue; float k = it->second.g.now(now); for (int i = k < 1 ? 0 : 1; i < 2; i++) { Id id = i ? it->second.to : it->second.from; const std::vector<ww::Value> *l = nullptr; if (auto o = g.own.find(id); o != g.own.end()) l = &o->second; else if (auto o = g.named.find(id); o != g.named.end()) if (auto x = node(o->second)) l = &x->values; if (l) for (auto &v : *l) if (v.what != ww::SPEED) s.add(v.what, ww::fraction(v.raw) * (i ? k : 1 - k)); } }
    if (!changes.empty()) for (uint64_t who : {t.id, NOBODY}) { auto it = changes.find({n.id, who}); if (it != changes.end()) { s.db += it->second.db.now(now); s.cents += it->second.cents.now(now); float m = it->second.mute.now(now); s.db += m <= .0001f ? -200 : 20 * log10f(m); } if (t.id == NOBODY) break; }
    if (bus && !ducks.empty()) for (auto it = ducks.lower_bound({n.id, 0}); it != ducks.end() && it->first.first == n.id; ++it) s.db += it->second.level.now(now) * it->second.volume;
}
static Heard listen(const Chain &c, const Thing &t) {
    Heard h; if (!c.place) return h; auto &pl = *c.place; if (!pl.inSpace) { h.side = std::clamp(pl.get(ww::PAN_X) / 100, -1.f, 1.f); return h; } auto *e = ear(t); Place at = t.at; if (pl.ownPath) { float *v = pl.vertex; h.distance = sqrtf(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); h.side = pl.turning && h.distance > .01f ? v[0] / h.distance : 0; }
    else { if (!e || !t.placed) return h; float best = 1e30f; if (!t.more.empty()) for (auto &m : t.more) { Vec d = m.at - e->at; if (dot(d, d) < best) { best = dot(d, d); at = m; } } h = hear(*e, at.at, .01f, 1e9f, LINEAR); h.gain = 1; if (!pl.turning) h.side = 0; }
    if (pl.falls && c.falloff && c.falloff->kind == ww::FALLOFF) {
        auto &f = *c.falloff; float db = 0; if (f.curve >= 0 && f.curve < (int)f.curves.size()) db = f.curves[f.curve](h.distance / std::max(.0001f, t.scale));
        if (f.cone && e && !pl.ownPath) { Vec to = e->at - at.at; float l = sqrtf(dot(to, to) * dot(at.ahead, at.ahead)), a = l > 0 ? acosf(std::clamp(dot(to, at.ahead) / l, -1.f, 1.f)) * 360 / 3.14159265f : 0; db += a <= f.inside ? 0 : a >= f.outside ? f.coneVolume : f.coneVolume * (a - f.inside) / std::max(.01f, f.outside - f.inside); }
        h.gain = db <= -90 ? 0 : powf(10, db / 20);
    }
    return h;
}
static float loudness(float db) { return db <= -90 ? 0 : powf(10, std::min(db, 24.f) / 20); }
/// Ends a voice at a moment, also if it was to end later anyway.
static void cut(const V &v, int fade, int64_t at) { if (!v || v->done() || v->fading >= 0) return; v->ending = false; v->stop(fade, at); }

/// One thing being played: a sound, or a container with what it plays.
struct Act {
    N n; Play &p; Act *up; int64_t start; Glide fade{1, 1}; int64_t gone = -1; bool paused = false, broken = false; float blend = 1, db = 0, cents = 0;
    Act(N n, Play &p, Act *up, int64_t start) : n(std::move(n)), p(p), up(up), start(start) { if (auto *d = this->n->value(ww::INITIAL_DELAY)) this->start += frames(1000 * std::max(0.f, ww::fraction(d->raw))); } virtual ~Act() = default;
    virtual void run(int64_t now, int len) = 0; virtual bool over() = 0; virtual int64_t ends() { return -1; } virtual void hush(int fade, int64_t at) = 0; virtual void each(const std::function<void(Act &)> &) { } virtual void seek(double, bool, int64_t) { } virtual double position(int64_t) { return -1; }
    bool still() const { for (auto *a = this; a; a = a->up) if (a->paused) return true; return false; }
    float level(int64_t now) const { float g = 1; for (auto *a = this; a; a = a->up) g *= a->fade.now(now) * a->blend; return g; }
    void leave(int64_t time, uint32_t how, int64_t now) { fade.go(0, time, how, now); gone = now + std::max<int64_t>(time, 0); }
};
static std::unique_ptr<Act> act(Id id, Play &p, Act *up, int64_t start);

struct Leaf; static std::vector<Leaf *> leaves;
struct Leaf : Act {
    Chain c; File f; Facts k; V v; std::vector<V> old; int left = 1; bool endless = false, begun = false, failed = false; int64_t from = 0, silence = -1, waited = 0; float plusDb = 0, plusCents = 0, pace = 1;
    Leaf(N node_, Play &p, Act *up, int64_t s) : Act(node_, p, up, s), c(chain(node_)) {
        for (auto &x : c.up) for (auto &r : x->ranges) { if (r.what == ww::VOLUME || r.what == ww::GAIN) plusDb += between(r.low, r.high); if (r.what == ww::PITCH) plusCents += between(r.low, r.high); }
        if (int type = n->media.plugin & 15; type == 2 || type == 5) { auto e = node(n->media.id); if (e && e->type == 0x00650002) { silence = frames(1000 * std::max(.001f, e->silence + between(e->silenceLow, e->silenceHigh))); return; } failed = true; static std::set<uint32_t> told; if (told.insert(n->media.plugin).second) say("wwise: sounds made by plug-in %08x stay silent", n->media.plugin); return; }
        if (!source(n->media, f) || !facts(f, k) || k.frames <= 0) { failed = true; static std::set<Id> told; if (told.size() < 20 && told.insert(n->media.id).second) say("wwise: sound %u (kind %08x) %s", n->media.id, n->media.plugin, f.size ? "can't be decoded" : "isn't there"); return; }
        if (!room()) { failed = true; return; } int times = (int)n->whole(ww::LOOP, 1); for (auto &r : n->ranges) if (r.what == ww::LOOP) times += (int)lrintf(between(r.low, r.high)); endless = times <= 0; left = std::max(1, times); v = make(0); leaves.push_back(this);
    }
    ~Leaf() override { leaves.erase(std::remove(leaves.begin(), leaves.end(), this), leaves.end()); for (auto &o : old) cut(o, 480, 0); cut(v, 480, 0); }
    V make(int64_t from) { return prepare(f, endless ? k.loops ? sound::Loop::OWN : sound::Loop::WHOLE : sound::Loop::ONCE, from); }
    /// Some may only be played so many at a time: then the newest isn't, or the oldest ends.
    bool room() {
        auto full = [&](const Node &x, bool all) { if (x.most <= 0) return true; std::vector<Leaf *> same; for (auto *l : leaves) if (!l->failed && l->gone < 0 && (all || l->p.who == p.who) && l->c.has(x.id)) same.push_back(l); if ((int)same.size() < x.most) return true; if (x.dropNew) return false; same.front()->leave(frames(15), 4, sound::clock()); return true; };
        for (auto &x : c.up) if (!full(*x, x->everywhere)) return false; for (auto &b : c.buses) if (!full(*b, true)) return false; return true;
    }
    int64_t span() const { return (int64_t)((double)k.frames * RATE / std::max(1, k.rate) / std::max(.01f, pace)); }
    int64_t ends() override { if (failed) return start; if (silence >= 0) return start + silence; return endless ? -1 : start + span() * left - (int64_t)((double)from * RATE / std::max(1, k.rate) / std::max(.01f, pace)); }
    bool over() override { if (failed) return true; if (silence >= 0) return sound::clock() >= start + silence; return begun && left <= 1 && v->done(); }
    void hush(int fade, int64_t at) override { for (auto &o : old) cut(o, fade, at); if (!begun) failed = true; cut(v, fade, at); left = 1; if (silence >= 0) silence = 0; }
    double position(int64_t) override { return v && k.rate > 0 ? v->position() * 1000. / k.rate : -1; }
    void seek(double to, bool part, int64_t now) override { if (failed || !v) return; from = std::clamp<int64_t>((int64_t)(part ? to * k.frames : to * k.rate / 1000), 0, std::max<int64_t>(0, k.frames - 1)); cut(v, 480, now); old.push_back(v); v = make(from); begun = false; start = now; waited = 0; }
    void set(const V &x, const Sum &s, const Heard &h, int64_t now) { x->speed = std::clamp(pace, .02f, 16.f); aim(*x, loudness(s.db + plusDb) * h.gain * p.who->gain * level(now), h); }
    void run(int64_t now, int len) override {
        if (failed) return; bool wait = still(); if (silence >= 0) { if (wait) start += len; return; } old.erase(std::remove_if(old.begin(), old.end(), [](const V &x) { return x->done(); }), old.end()); v->paused = wait; for (auto &o : old) o->paused = wait; if (wait) { if (!begun || !v->started) { start += len; v->begin += len; } return; }
        Sum s; for (auto &x : c.up) weigh(*x, *p.who, &p, now, s, false); for (auto &b : c.buses) { weigh(*b, *p.who, &p, now, s, true); if (begun) sounding.insert(b->id); } for (auto *a = (Act *)this; a; a = a->up) { s.db += a->db; s.cents += a->cents; }
        pace = powf(2, std::clamp(s.cents + plusCents, -4800.f, 4800.f) / 1200) * s.speed; auto h = listen(c, *p.who); if (!v->done() || !begun) set(v, s, h, now); for (auto &o : old) set(o, s, h, now);
        if (!begun && start < now + AHEAD && (v->ready() || v->done() || (waited += len) > RATE * 10)) { begun = true; if (start < now) start = now; v->begin = start; sound::play(v); }
        if (broken && endless && begun && gone < 0) { int64_t end = k.loops ? k.loopEnd : k.frames; endless = false; left = 1; cut(v, 64, now + (int64_t)((end - v->position()) * (double)RATE / k.rate / pace)); } if (broken) left = 1;
        if (begun && left > 1 && start + span() < now + RATE) { old.push_back(v); left--; int64_t next = start + span() - (int64_t)((double)from * RATE / k.rate / pace); from = 0; start = next; v = make(0); v->begin = start; set(v, s, h, now); sound::play(v); }
    }
};

/// What a container played last, so that it doesn't come again at once: for each thing on its own, or for all.
struct Memory { size_t at = 0; std::vector<Id> bag, last; }; static std::map<std::pair<Id, uint64_t>, Memory> memories;
static Id draw(const std::vector<std::pair<Id, int>> &list, bool weighted, bool shuffle, int avoid, Memory &m) {
    if (list.empty()) return 0; std::vector<std::pair<Id, int>> from; if (shuffle && m.bag.empty()) for (auto &x : list) m.bag.push_back(x.first);
    for (auto &x : list) { if (shuffle && std::find(m.bag.begin(), m.bag.end(), x.first) == m.bag.end()) continue; if (list.size() > 1 && std::find(m.last.end() - std::min<size_t>(m.last.size(), std::min<size_t>(shuffle ? 1 : (size_t)std::max(0, avoid), list.size() - 1)), m.last.end(), x.first) != m.last.end()) continue; from.push_back(x); }
    if (from.empty()) from = list; double all = 0; for (auto &x : from) all += weighted ? std::max(0, x.second) : 1; double hit = chance() * all; Id id = from.back().first; for (auto &x : from) if ((hit -= weighted ? std::max(0, x.second) : 1) < 0) { id = x.first; break; }
    if (shuffle) if (auto it = std::find(m.bag.begin(), m.bag.end(), id); it != m.bag.end()) m.bag.erase(it); m.last.push_back(id); if (m.last.size() > 64) m.last.erase(m.last.begin()); return id;
}

/// One after another or at random: a single one each time, or all of them in a row.
struct Row : Act {
    std::vector<std::unique_ptr<Act>> kids; std::vector<Id> order; size_t at = 0; int rounds = 1; bool endless = false, done = false, back = false, first = true; int bad = 0; int64_t when = 0;
    Row(N node_, Play &p, Act *up, int64_t s) : Act(node_, p, up, s) { rounds = n->loop ? std::max(1, n->loop + (int)lrintf(between((float)n->loopLow, (float)n->loopHigh))) : 1; endless = n->loop == 0; when = start; if (!n->goesOn) { Id id = pick(); done = true; if (auto a = id ? act(id, p, this, start) : nullptr) kids.push_back(std::move(a)); } else more(start); }
    Memory &memory() { return memories[{n->id, n->shared ? NOBODY : p.who->id}]; }
    Id pick() { auto &m = memory(); if (n->list.empty()) return 0; return n->sequence ? n->list[m.at++ % n->list.size()].first : draw(n->list, n->weighted, n->shuffle, n->avoid, m); }
    Id next() {
        if (broken) return 0; if (at >= order.size()) { if (!first && !endless && --rounds <= 0) return 0; order.clear(); at = 0; if (n->sequence) { for (auto &x : n->list) order.push_back(x.first); if (back) std::reverse(order.begin(), order.end()); if (n->backwards) back = !back; } else for (size_t i = 0; i < n->list.size(); i++) order.push_back(draw(n->list, n->weighted, n->shuffle, n->avoid, memory())); first = false; }
        return at < order.size() ? order[at++] : 0;
    }
    void more(int64_t s) { Id id = next(); auto a = id ? act(id, p, this, s) : nullptr; if (!id) { done = true; return; } when = s; if (!a) { if (++bad > (int)n->list.size() * 2) done = true; return; } kids.push_back(std::move(a)); }
    void run(int64_t now, int len) override {
        for (auto &k : kids) k->run(now, len); if (kids.size() > 1) kids.erase(std::remove_if(kids.begin(), kids.end() - 1, [](auto &k) { return k->over(); }), kids.end() - 1); if (done || gone >= 0) return; if (still()) { when += len; return; }
        double t = n->time + between(n->timeLow, n->timeHigh); if (kids.empty()) { more(now); return; } auto &last = *kids.back(); int64_t e = last.ends(), T = frames(std::max(0., t));
        if (n->transition == 5) { if (when + T < now + RATE / 2) more(std::max(now, when + std::max<int64_t>(T, 480))); return; }
        if (last.over() && (e < 0 || e < now)) { more(n->transition == 3 ? std::max(now, e + T) : now); return; } if (e < 0 || e - (n->transition == 1 || n->transition == 2 ? T : 0) > now + AHEAD / 2) return;
        if (n->transition == 1 || n->transition == 2) { T = std::min(T, std::max<int64_t>(0, (e - last.start) / 2)); if (last.start + T > now + RATE) return; auto *old = &last; size_t had = kids.size(); more(e - T); if (kids.size() > had) { uint32_t h = n->transition == 2 ? 1 : 4; old->fade = {1, 0, e - T, T, n->transition == 2 ? 7u : 4u}; kids.back()->fade = {0, 1, e - T, T, h}; } }
        else more(n->transition == 3 ? e + T : e);
    }
    bool over() override { if (!done) return false; for (auto &k : kids) if (!k->over()) return false; return true; } int64_t ends() override { return done && !kids.empty() ? kids.back()->ends() : -1; }
    void hush(int fade, int64_t at) override { done = true; for (auto &k : kids) k->hush(fade, at); } void each(const std::function<void(Act &)> &f) override { for (auto &k : kids) f(*k); }
    void seek(double to, bool part, int64_t now) override { if (!kids.empty()) kids.back()->seek(to, part, now); } double position(int64_t now) override { return kids.empty() ? -1 : kids.back()->position(now); }
};

/// What a switch or a state says; if it is to keep up with it, something else as soon as that changes.
struct Pick : Act {
    struct Kid { Id id; std::unique_ptr<Act> a; bool leaving = false; }; std::vector<Kid> kids; Id value = 0; bool nothing = true;
    Pick(N node_, Play &p, Act *up, int64_t s) : Act(node_, p, up, s) { value = chosen(n->by, *p.who, &p, sound::clock()); turn(start, true); }
    const ww::Choice *how(Id id) const { for (auto &c : n->choice) if (c.node == id) return &c; return nullptr; }
    void turn(int64_t at, bool first) {
        auto it = n->choices.find(value ? value : n->other); static const std::vector<Id> none; auto &want = it == n->choices.end() ? none : it->second; nothing = want.empty(); auto wanted = [&](Id id) { return std::find(want.begin(), want.end(), id) != want.end(); };
        for (auto &k : kids) if (!k.leaving && !wanted(k.id)) { auto *c = how(k.id); k.leaving = true; if (!c || c->stops) k.a->leave(frames(c ? c->out : 0), 4, at); }
        for (Id id : want) { bool there = false; for (auto &k : kids) if (k.id == id && !k.leaving) there = true; auto *c = how(id); if (there && c && c->goesOn) continue; if (there) continue; if (auto a = act(id, p, this, at)) { if (!first && c && c->in > 0) a->fade = {0, 1, at, frames(c->in), 4}; kids.push_back({id, std::move(a)}); } }
    }
    void run(int64_t now, int len) override { if (n->goesOn && gone < 0 && !still()) { Id v = chosen(n->by, *p.who, &p, now); if (v != value) { value = v; turn(now, false); } } for (auto &k : kids) { k.a->run(now, len); if (k.a->gone >= 0 && now >= k.a->gone) k.a->hush(64, now); } kids.erase(std::remove_if(kids.begin(), kids.end(), [](auto &k) { return k.a->over(); }), kids.end()); }
    bool over() override { return gone >= 0 ? kids.empty() : kids.empty() && !(n->goesOn && nothing); } int64_t ends() override { return n->goesOn || kids.size() != 1 ? -1 : kids[0].a->ends(); }
    void hush(int fade, int64_t at) override { for (auto &k : kids) k.a->hush(fade, at); gone = at; } void each(const std::function<void(Act &)> &f) override { for (auto &k : kids) f(*k.a); }
    void seek(double to, bool part, int64_t now) override { for (auto &k : kids) k.a->seek(to, part, now); } double position(int64_t now) override { return kids.empty() ? -1 : kids[0].a->position(now); }
};

/// All at once, each as loud as a parameter wants it.
struct Mix : Act {
    std::vector<std::pair<Id, std::unique_ptr<Act>>> kids;
    Mix(N node_, Play &p, Act *up, int64_t s) : Act(node_, p, up, s) { for (Id id : n->children) if (auto a = act(id, p, this, start)) kids.push_back({id, std::move(a)}); }
    void run(int64_t now, int len) override {
        for (auto &k : kids) { k.second->blend = 1; Sum s; for (auto &l : n->layers) for (auto &part : l.parts) if (part.first == k.first) { if (l.by && l.type == 0 && !part.second.points.empty()) k.second->blend *= std::clamp(part.second(param(l.by, *p.who, &p, now)), 0.f, 1.f); for (auto &r : l.rtpcs) if (r.type == 0) s.add(r.what, r.curve(param(r.id, *p.who, &p, now))); } k.second->db = s.db; k.second->cents = s.cents; k.second->run(now, len); }
        kids.erase(std::remove_if(kids.begin(), kids.end(), [](auto &k) { return k.second->over(); }), kids.end());
    }
    bool over() override { return kids.empty(); } int64_t ends() override { int64_t e = 0; for (auto &k : kids) { auto x = k.second->ends(); if (x < 0) return -1; e = std::max(e, x); } return e; }
    void hush(int fade, int64_t at) override { for (auto &k : kids) k.second->hush(fade, at); } void each(const std::function<void(Act &)> &f) override { for (auto &k : kids) f(*k.second); }
    void seek(double to, bool part, int64_t now) override { for (auto &k : kids) k.second->seek(to, part, now); } double position(int64_t now) override { return kids.empty() ? -1 : kids[0].second->position(now); }
};

// ---- music: segments with tracks, playlists of them, and switches between those --------------------------------------------------------------
static void post(Play &p, uint32_t type, std::initializer_list<std::pair<const char *, int64_t>> what, const char *text = nullptr); static P start(Id event, T who, uint32_t flags, int64_t cookie, P into);
static int64_t bits(float f) { int64_t x = 0; memcpy(&x, &f, 4); return x; }
struct Part {   // a segment being played; its time 0 is at `zero`
    struct Run { const ww::Clip *c; int track, sub; double a, b; std::vector<const ww::Automation *> autos; V v; bool made = false, placed = false; };
    struct Track { N n; Chain c; int sub = -1; Id value = 0; std::map<int, Glide> subs; }; N n; int64_t zero; double entry = 0, exit = 0, length = 0, from, until; Glide fade{1, 1}; int64_t end = -1; std::vector<Track> tracks; std::vector<Run> runs; bool begun = false, dead = false;
    double beat = 500, bar = 2000, grid = 1000, gridAt = 0; double told = -1e18;
    static double entryOf(const ww::Score &m) { for (auto &c : m.cues) if (c.id == 43573010) return c.at; return m.cues.empty() ? 0 : m.cues.front().at; }
    Part(N seg, const Play &p, double from_, int64_t zero_) : n(std::move(seg)), zero(zero_), from(from_) {
        auto &m = *n->music; length = m.length; exit = length; entry = entryOf(m); if (!m.cues.empty()) exit = m.cues.back().at; for (auto &c : m.cues) if (c.id == 1539036744) exit = c.at; if (exit <= entry + 1) exit = std::max(length, entry + 10); length = std::max(length, exit); until = length;
        for (N x = n; x; x = x->parent ? node(x->parent) : nullptr) if (x->music && x->music->ownMeter && x->music->tempo > 0) { auto &s = *x->music; beat = 60000 / s.tempo * 4 / std::max(1, s.beatValue); bar = beat * std::max(1, s.beats); grid = s.grid > 1 ? s.grid : bar; gridAt = s.gridOffset; break; }
        for (Id id : n->children) { auto t = node(id); if (!t || t->kind != ww::TRACK) continue; auto &s = *t->music; Track k{t, chain(t)}; if (s.type == 1 || s.type == 2) { auto &mem = memories[{t->id, p.who->id}]; std::vector<std::pair<Id, int>> l; for (int i = 0; i < s.tracks; i++) l.push_back({(Id)i + 1, 1}); k.sub = s.type == 2 ? (int)(mem.at++ % std::max(1, s.tracks)) : (int)draw(l, false, false, 1, mem) - 1; }
            if (s.type == 3) { k.value = chosen(s.by, *p.who, &p, sound::clock()); for (int i = 0; i < (int)s.per.size(); i++) { float on = s.per[i] == (k.value ? k.value : s.other); k.subs[i] = {on, on}; } }
            for (size_t i = 0; i < s.clips.size(); i++) { auto &c = s.clips[i]; if (k.sub >= 0 && (int)c.track != k.sub) continue; Run r{&c, (int)tracks.size(), (int)c.track, c.at + c.trim, c.at + c.length + c.cut, {}, nullptr}; if (c.event) r.b = r.a = c.at; for (auto &a : s.automations) if (a.clip == i && (a.type == 0 || a.type == 3 || a.type == 4)) r.autos.push_back(&a); runs.push_back(std::move(r)); } tracks.push_back(std::move(k)); }
    }
    ~Part() { for (auto &r : runs) cut(r.v, 480, 0); } int64_t when(double ms) const { return zero + frames(ms); } double at(int64_t t) const { return (t - zero) * 1000. / RATE; }
    void make(int64_t now) {
        for (auto &r : runs) { if (r.made || r.c->event) continue; double a = std::max(r.a, from); if (when(a) > now + AHEAD) continue; r.made = true; if (std::min(r.b, until) <= a) continue; const ww::Media *m = nullptr; for (auto &x : tracks[r.track].n->music->media) if (x.id == r.c->media) m = &x; File f; Facts k; if (!m || !source(*m, f) || !facts(f, k) || k.frames <= 0) { static std::set<Id> told; if (told.size() < 20 && told.insert(r.c->media).second) say("wwise: music %u %s", r.c->media, f.size ? "can't be decoded" : "isn't there"); continue; }
            double len = r.c->length > 0 ? r.c->length : k.frames * 1000. / k.rate, o = fmod(a - r.c->at, len); if (o < 0) o += len; r.v = prepare(f, r.b - r.a > len + 1 || r.c->trim < 0 || r.c->cut > 0 ? sound::Loop::WHOLE : sound::Loop::ONCE, std::min<int64_t>(k.frames - 1, (int64_t)(o * k.rate / 1000))); }
    }
    bool ready() const { for (auto &r : runs) if (r.v && !r.placed && !r.v->ready() && !r.v->done()) return false; return true; }
    void run(int64_t now, int len, const Act &act, Play &p) {
        make(now); if (dead) return; float g = fade.now(now) * act.level(now) * p.who->gain; if (end >= 0 && now >= end) { hush(64, now); return; } double pos = at(now);
        std::vector<std::pair<float, Heard>> loud; for (auto &t : tracks) { Sum s; for (auto &x : t.c.up) weigh(*x, *p.who, &p, now, s, false); for (auto &b : t.c.buses) { weigh(*b, *p.who, &p, now, s, true); if (begun) sounding.insert(b->id); } loud.push_back({loudness(s.db), listen(t.c, *p.who)});
            if (t.n->music->type == 3) { auto &m = *t.n->music; Id v = chosen(m.by, *p.who, &p, now); if (v != t.value) { t.value = v; for (auto &x : t.subs) { float on = m.per[x.first] == (v ? v : m.other); if (x.second.b != on) { auto &f = on > 0 ? m.in : m.out; x.second.go(on, frames(f.time), f.how, now); } } } } }
        for (auto &r : runs) {
            if (r.c->event) { if (!r.placed && begun && now >= when(r.a) && r.a >= from - 1 && r.a < until) { r.placed = true; ::start(r.c->event, p.who, 0, 0, plays.count(p.id) ? plays[p.id] : nullptr); } continue; } if (!r.v || r.v->done()) continue; auto &t = tracks[r.track]; float k = g * loud[r.track].first * loud[r.track].second.gain;
            if (t.n->music->type == 3) { auto it = t.subs.find(r.sub); k *= it == t.subs.end() ? 0 : it->second.now(now); } for (auto *a : r.autos) { float y = a->curve((float)((pos - r.a) / 1000)); k *= std::max(0.f, a->type == 0 ? y + 1 : y); } aim(*r.v, k, loud[r.track].second); r.v->paused = false;
            if (!r.placed && begun && (r.v->ready() || when(std::max(r.a, from)) <= now)) { r.placed = true; r.v->begin = when(std::max(r.a, from)); cut(r.v, 96, when(std::min(r.b, until))); sound::play(r.v); }
        }
    }
    void limit(double ms) { until = std::min(until, ms); for (auto &r : runs) if (r.placed && r.v && r.b > until) cut(r.v, 96, when(until)); }
    void hush(int f, int64_t at) { dead = true; for (auto &r : runs) cut(r.v, f, at); } void hold(bool on, int len) { if (on) { zero += len; if (end >= 0) end += len; if (fade.at) fade.at += len; } for (auto &r : runs) if (r.v) { r.v->paused = on; if (on && !r.v->started) { r.v->begin += len; if (r.v->ending) r.v->endAt += len; } else if (on && r.v->ending) r.v->endAt += len; } }
    bool over(int64_t now) const { return dead || now >= when(until); }
};
/// The way through a playlist: groups in groups, each in order or at random, once, several times or for ever.
struct Walk {
    struct Level { const ww::Item *t; int left; std::vector<int> order; size_t i = 0; }; N list; uint64_t who; std::vector<Level> up;
    static int times(const ww::Item &t) { return t.loop == 0 ? -1 : std::max(1, t.loop + (int)lrintf(between((float)t.low, (float)t.high))); }
    Walk(N l, uint64_t who) : list(std::move(l)), who(who) { if (!list->music->list.empty()) { auto &t = list->music->list[0]; up.push_back({&t, times(t), {}}); } }
    const ww::Item *next() {
        for (int guard = 0; !up.empty() && guard < 1000; guard++) {
            auto &l = up.back(); auto &t = *l.t; if (t.items.empty()) { if (l.left == 0 || !t.segment) { up.pop_back(); continue; } if (l.left > 0) l.left--; return &t; }
            if (l.i >= l.order.size()) { if (l.left == 0) { up.pop_back(); continue; } if (l.left > 0) l.left--; l.i = 0; l.order.clear(); int k = (int)t.items.size(); auto &m = memories[{t.id, who}]; std::vector<std::pair<Id, int>> w; for (int i = 0; i < k; i++) w.push_back({(Id)i + 1, (int)t.items[i].weight});
                if (t.type == 1) l.order.push_back((int)(m.at++ % k)); else if (t.type == 2 || t.type == 3) for (int i = 0; i < (t.type == 3 ? 1 : k); i++) l.order.push_back((int)draw(w, t.weighted, t.shuffle, t.avoid, m) - 1); else for (int i = 0; i < k; i++) l.order.push_back(i); }
            auto &c = t.items[std::clamp(l.order[l.i++], 0, (int)t.items.size() - 1)]; up.push_back({&c, times(c), {}});
        }
        return nullptr;
    }
};
struct Music : Act {
    std::vector<Id> path; std::shared_ptr<Walk> walk; std::vector<std::shared_ptr<Part>> parts, extra; std::shared_ptr<Part> cur, next; bool begun = false, ended = false, single = false; int64_t waited = 0; std::map<Id, double> lastExit;
    struct Change { std::vector<Id> path; std::shared_ptr<Walk> walk; std::shared_ptr<Part> part, between; int64_t sync, lead; ww::Rule rule; bool atExit = false; double unit = 0; int64_t waited = 0; }; std::unique_ptr<Change> change;
    Music(N node_, Play &p, Act *up, int64_t s) : Act(node_, p, up, s) { path = way(sound::clock()); if (auto seg = first(path, walk)) { cur = std::make_shared<Part>(seg, p, 0, start); auto *r = path.size() > 1 ? rule(*n, {0}, path, seg->id) : nullptr; if (r && !r->pre) cur->from = cur->entry; if (r && r->in.time > 0) cur->fade = {0, 1, start, frames(r->in.time), r->in.how}; cur->zero = start - frames(cur->from); parts.push_back(cur); cur->make(sound::clock()); } }
    /// Which playlist or segment it is now, and the switches on the way there.
    static Id leaf(const ww::Branch &b, const std::vector<Id> &want, size_t d) { if (d == want.size() || b.next.empty()) return d == want.size() ? b.node : 0; for (int any = 0; any < 2; any++) for (auto &c : b.next) if (c.key == (any ? 0 : want[d])) if (Id id = leaf(c, want, d + 1)) return id; return 0; }
    std::vector<Id> way(int64_t now) { std::vector<Id> w; N x = n; for (int i = 0; x && i < 16; i++) { w.push_back(x->id); if (x->kind != ww::MUSIC_SWITCH) return w; std::vector<Id> want; for (auto &a : x->music->path) want.push_back(chosen(a, *p.who, &p, now)); Id id = leaf(x->music->tree, want, 0); x = id ? node(id) : nullptr; } w.push_back(0); return w; }
    N first(const std::vector<Id> &w, std::shared_ptr<Walk> &walk) { walk = nullptr; auto l = w.back() ? node(w.back()) : nullptr; if (!l) return nullptr; if (l->kind == ww::SEGMENT) return l; if (l->kind != ww::MUSIC_LIST) return nullptr; walk = std::make_shared<Walk>(l, p.who->id); auto *t = walk->next(); auto s = t ? node(t->segment) : nullptr; return s && s->kind == ww::SEGMENT ? s : nullptr; }
    static const ww::Rule *rule(const Node &owner, const std::vector<Id> &from, const std::vector<Id> &to, Id segment) {
        auto fits = [](const std::vector<Id> &l, const std::vector<Id> &have, Id also) { for (Id x : l) { if (x == ~0u) { if (have.size() != 1 || have[0]) return true; } else if (x == also) return true; else if (std::find(have.begin(), have.end(), x) != have.end()) return true; } return false; };
        if (owner.music) for (auto r = owner.music->rules.rbegin(); r != owner.music->rules.rend(); ++r) if (fits(r->from, from, from.empty() ? 0 : from.back()) && fits(r->to, to, segment)) return &*r; return nullptr;
    }
    /// Plans the way from what is heard now to something else.
    void turn(std::vector<Id> to, int64_t now) {
        size_t same = 0; while (same + 1 < path.size() && same + 1 < to.size() && path[same + 1] == to[same + 1]) same++; auto owner = node(path[same]); auto c = std::make_unique<Change>(); c->path = to; N seg = first(to, c->walk);
        std::vector<Id> old(path.begin() + std::min(same + 1, path.size() - 1), path.end()), fresh(to.begin() + std::min(same + 1, to.size() - 1), to.end()); if (cur) old.push_back(cur->n->id); else old = {0}; if (!seg) fresh = {0}; if (auto *r = owner ? rule(*owner, old, fresh, seg ? seg->id : 0) : nullptr) c->rule = *r; else { c->rule.post = c->rule.pre = true; if (cur) c->rule.out.time = 100; }
        auto &r = c->rule; if (r.jumpType == 1 && r.jump && c->walk) { Walk again(c->walk->list, p.who->id); for (int i = 0; i < 500; i++) { auto *t = again.next(); if (!t) break; if (t->id == r.jump) if (auto s = node(t->segment)) { seg = s; *c->walk = again; break; } } }
        double lead = std::max({0., (double)(r.out.time - r.out.offset), (double)-r.in.offset}); if (seg && r.pre && r.entry == 0) lead = std::max(lead, Part::entryOf(*seg->music)); c->lead = frames(lead) + 480; int64_t S = now + c->lead + 2880;
        if (cur) { double e = cur->at(S) - cur->entry, out = cur->exit - cur->entry, x = -1; int s = (int)r.sync; if (s == 1 || s == 2 || s == 3) { c->unit = s == 1 ? cur->grid : s == 2 ? cur->bar : cur->beat; double o = s == 1 ? cur->gridAt : 0; x = o + ceil((e - o) / c->unit - 1e-6) * c->unit; } if (s == 4 || s == 5) for (auto &q : cur->n->music->cues) if (q.at - cur->entry >= e && q.at < cur->exit && (!r.cue || q.id == r.cue)) { x = q.at - cur->entry; break; }
            if (s >= 6 && s <= 8) c->atExit = true; else if ((s >= 1 && s <= 5) && (x < 0 || x > out)) c->atExit = true; if (c->atExit) { S = cur->when(cur->exit); if (S < now + 480 && next) S = next->when(next->exit); S = std::max(S, now + 480); c->unit = 0; } else if (x >= 0) S = cur->when(cur->entry + x); }
        c->sync = S; int64_t mid = 0; if (r.segment) if (auto t = node(r.segment); t && t->kind == ww::SEGMENT) { c->between = std::make_shared<Part>(t, p, 0, 0); auto &b = *c->between; b.zero = S - frames(b.entry); b.from = r.segmentPre ? 0 : b.entry; if (!r.segmentPost) b.until = b.exit; if (r.segmentIn.time > 0) b.fade = {0, 1, S + frames(r.segmentIn.offset), frames(r.segmentIn.time), r.segmentIn.how}; mid = frames(b.exit - b.entry); }
        if (seg) { c->part = std::make_shared<Part>(seg, p, 0, 0); auto &d = *c->part; double E = d.entry; if (r.entry == 1 && cur) E = d.entry + fmod(std::max(0., cur->at(S) - cur->entry), std::max(10., d.exit - d.entry)); else if ((r.entry == 2 || r.entry == 3) && !seg->music->cues.empty()) { std::vector<double> l; for (auto &q : seg->music->cues) if (q.at < d.exit && (r.entry == 2 || (q.id != 43573010 && q.id != 1539036744)) && (!r.entryCue || q.id == r.entryCue)) l.push_back(q.at); if (!l.empty()) E = l[(size_t)(chance() * l.size())]; } else if (r.entry == 4) if (auto it = lastExit.find(to.back()); it != lastExit.end() && it->second < d.exit) E = it->second;
            d.zero = S + mid - frames(E); d.from = r.entry == 0 && r.pre ? 0 : std::max(0., E + std::min(0, r.in.offset)); if (r.in.time > 0) d.fade = {0, 1, S + mid + frames(r.in.offset), frames(r.in.time), r.in.how}; d.make(now + c->lead); } if (c->between) c->between->make(now + c->lead); change = std::move(c);
    }
    static void later(Part &q, int64_t by) { q.zero += by; q.fade.at += by; }
    void commit(int64_t now) {
        auto c = std::move(change); auto &r = c->rule; if (next) { next->hush(64, now); next = nullptr; } if (cur) { lastExit[path.back()] = cur->at(c->sync); int64_t off = c->sync + frames(r.out.offset); if (r.out.time > 0) { cur->fade = {cur->fade.now(now), 0, off - frames(r.out.time), frames(r.out.time), r.out.how}; cur->end = off; } else if (!c->atExit || !r.post) cur->limit(cur->at(std::max(c->sync, off))); else cur->until = cur->length; }
        if (c->between) { c->between->begun = true; parts.push_back(c->between); if (r.segmentOut.time > 0) { int64_t off = c->between->when(c->between->exit) + frames(r.segmentOut.offset); c->between->fade = {1, 0, off - frames(r.segmentOut.time), frames(r.segmentOut.time), r.segmentOut.how}; c->between->end = off; } } path = c->path; walk = c->walk; cur = c->part; ended = false; if (cur) { cur->begun = true; parts.push_back(cur); }
    }
    void run(int64_t now, int len) override {
        if (still()) { for (auto &q : parts) q->hold(true, len); for (auto &q : extra) q->hold(true, len); if (next) next->hold(true, len); if (change) { change->sync += len; if (change->part) change->part->hold(true, len); if (change->between) change->between->hold(true, len); } return; }
        if (!begun) { if (cur) cur->make(now); if (cur && !cur->ready() && (waited += len) < RATE * 10) { cur->zero += len; cur->fade.at += len; if (gone >= 0) gone += len; return; } if (cur) { if (cur->when(cur->from) < now) later(*cur, now - cur->when(cur->from)); cur->begun = true; } begun = true; }
        if (gone < 0) { auto w = way(now); if (w != (change ? change->path : path)) { if (change && w == path) change = nullptr; else { change = nullptr; turn(w, now); } } }
        if (change) { auto &c = *change; if (c.part) c.part->make(now + c.lead); if (c.between) c.between->make(now + c.lead); if (now + c.lead + len >= c.sync) { bool ready = (!c.part || c.part->ready()) && (!c.between || c.between->ready()); if (ready || (c.waited += len) > RATE * 10 || (c.atExit && now + len >= c.sync)) commit(now); else if (!c.atExit) { int64_t by = c.unit > 0 ? frames(c.unit) : len; c.sync += by; if (c.part) later(*c.part, by); if (c.between) later(*c.between, by); } } }
        if (cur && !next && !ended && !(change && change->atExit && change->sync <= cur->when(cur->exit)) && cur->when(cur->exit) < now + AHEAD) {
            const ww::Item *t = walk ? walk->next() : nullptr; auto seg = t && !broken ? node(t->segment) : nullptr; if (!seg || seg->kind != ww::SEGMENT) ended = true; else { auto *r = rule(*walk->list, {cur->n->id, t->id}, {seg->id, t->id}, seg->id); next = std::make_shared<Part>(seg, p, 0, 0); int64_t S = cur->when(cur->exit); bool pre = !r || r->pre, post = !r || r->post;
                if (r && r->segment) if (auto b = node(r->segment); b && b->kind == ww::SEGMENT) { auto q = std::make_shared<Part>(b, p, 0, 0); q->zero = S - frames(q->entry); q->from = r->segmentPre ? 0 : q->entry; if (!r->segmentPost) q->until = q->exit; q->begun = true; S += frames(q->exit - q->entry); parts.push_back(q); }
                next->zero = S - frames(next->entry); next->from = pre ? std::max(0., next->at(now + 480)) : next->entry; if (next->from >= next->entry) next->from = std::min(next->from, next->entry); if (r && r->in.time > 0) next->fade = {0, 1, S + frames(r->in.offset), frames(r->in.time), r->in.how}; if (r && r->out.time > 0) { int64_t off = cur->when(cur->exit) + frames(r->out.offset); cur->fade = {cur->fade.now(now), 0, off - frames(r->out.time), frames(r->out.time), r->out.how}; cur->end = off; } else if (!post) cur->limit(cur->exit); next->begun = true; } }
        if (next && now >= next->when(next->from)) { if (std::find(parts.begin(), parts.end(), next) == parts.end()) parts.push_back(next); } else if (next) next->run(now, len, *this, p); if (cur && next && now >= next->when(next->entry)) { cur = next; next = nullptr; }
        for (size_t i = 0; i < parts.size(); i++) parts[i]->run(now, len, *this, p); for (auto &q : extra) q->run(now, len, *this, p); beats(now, len); auto old = [&](const std::shared_ptr<Part> &q) { return q->over(now) && (q != cur || ended); }; if (cur && old(cur)) cur = nullptr;
        parts.erase(std::remove_if(parts.begin(), parts.end(), old), parts.end()); extra.erase(std::remove_if(extra.begin(), extra.end(), old), extra.end());
    }
    /// Tells the game about beats, bars and marks as they are heard.
    void beats(int64_t now, int len) {
        if (!cur || !p.wants || !(p.flags & 0x7F00)) return; double a = cur->told < -1e17 ? std::max(cur->from, cur->at(now) - 20) : cur->told, b = cur->at(now + len); if (b <= a) return; cur->told = b; auto tell = [&](uint32_t type, const char *name) { auto &c = *cur; post(p, type, {{"musicSyncType", type}, {"segmentInfo_iCurrentPosition", (int64_t)(c.at(now) - c.entry)}, {"segmentInfo_iPreEntryDuration", (int64_t)c.entry}, {"segmentInfo_iActiveDuration", (int64_t)(c.exit - c.entry)}, {"segmentInfo_iPostExitDuration", (int64_t)(c.length - c.exit)}, {"segmentInfo_fBeatDuration", bits((float)(c.beat / 1000))}, {"segmentInfo_fBarDuration", bits((float)(c.bar / 1000))}, {"segmentInfo_fGridDuration", bits((float)(c.grid / 1000))}, {"segmentInfo_fGridOffset", bits((float)(c.gridAt / 1000))}}, name); };
        auto crossed = [&](double unit, double o) { double k = ceil((a - cur->entry - o) / unit - 1e-9); double x = cur->entry + o + k * unit; return x >= a && x < b && x >= cur->entry - .5 && x < cur->exit - .5; }; if (cur->entry >= a && cur->entry < b && p.flags & 0x400) tell(0x400, nullptr); if (p.flags & 0x100 && crossed(cur->beat, 0)) tell(0x100, nullptr); if (p.flags & 0x200 && crossed(cur->bar, 0)) tell(0x200, nullptr); if (p.flags & 0x1000 && crossed(cur->grid, cur->gridAt)) tell(0x1000, nullptr);
        if (p.flags & 0x2000) for (auto &q : cur->n->music->cues) if (q.id != 43573010 && q.id != 1539036744 && q.at >= a && q.at < b) tell(0x2000, q.name.c_str()); if (cur->exit >= a && cur->exit < b && p.flags & 0x800) tell(0x800, nullptr);
    }
    void trigger(Id id, int64_t now) {
        if (!cur) return; std::vector<N> l{cur->n}; for (auto it = path.rbegin(); it != path.rend(); ++it) if (auto x = node(*it)) l.push_back(x); for (auto &x : l) if (x->music) for (auto &s : x->music->stingers) if (s.trigger == id) { auto seg = node(s.segment); if (!seg || seg->kind != ww::SEGMENT) return; auto q = std::make_shared<Part>(seg, p, 0, 0); int64_t S = now + 2880; double u = s.sync == 1 ? cur->grid : s.sync == 2 ? cur->bar : s.sync == 3 ? cur->beat : 0; if (u > 0) S = cur->when(cur->entry + ceil((cur->at(S) - cur->entry) / u) * u); else if (s.sync >= 4) S = std::max(S, cur->when(cur->exit)); q->zero = S - frames(q->entry); q->from = std::max(0., q->at(now + 960)); q->begun = true; extra.push_back(q); return; }
    }
    bool over() override { if (gone >= 0 || ended) return parts.empty() && extra.empty() && begun; return begun && !cur && !change && path.back() != 0 && parts.empty(); }
    void hush(int f, int64_t at) override { for (auto &q : parts) q->hush(f, at); for (auto &q : extra) q->hush(f, at); if (next) next->hush(f, at); next = cur = nullptr; change = nullptr; ended = begun = true; if (gone < 0) gone = at; }
    double position(int64_t now) override { return cur ? cur->at(now) - cur->entry : -1; } void seek(double to, bool part, int64_t now) override { if (!cur) return; auto c = std::make_unique<Change>(); c->path = path; c->walk = walk; c->rule.out.time = 20; c->rule.out.offset = 20; c->lead = 480; c->sync = now + 4800; double E = cur->entry + (part ? to * (cur->exit - cur->entry) : to); c->part = std::make_shared<Part>(cur->n, p, std::clamp(E, 0., cur->exit), 0); c->part->zero = c->sync - frames(c->part->from); c->part->make(now + 480); change = std::move(c); }
};
static std::unique_ptr<Act> act(Id id, Play &p, Act *up, int64_t start) {
    int deep = 0; for (auto *a = up; a; a = a->up) deep++; auto n = node(id); if (!n || deep > 32) { static std::set<Id> told; if (told.size() < 20 && told.insert(id).second) say("wwise: object %u isn't loaded", id); return nullptr; }
    switch (n->kind) { case ww::SOUND: return std::make_unique<Leaf>(n, p, up, start); case ww::RANDOM: return std::make_unique<Row>(n, p, up, start); case ww::SWITCH: return std::make_unique<Pick>(n, p, up, start); case ww::LAYERS: return std::make_unique<Mix>(n, p, up, start); case ww::SEGMENT: case ww::MUSIC_LIST: case ww::MUSIC_SWITCH: return std::make_unique<Music>(n, p, up, start); default: return nullptr; }
}

// ---- events and their actions ----------------------------------------------------------------------------------------------------------
static void visit(Act &a, const std::function<void(Act &)> &f) { f(a); a.each([&](Act &k) { visit(k, f); }); }
/// The topmost of what is played that belongs to `target` (0: everything), of one thing or of all.
static void those(Id target, const Thing *who, const std::vector<Id> &except, const std::function<void(Act &)> &f) {
    std::function<void(Act &)> look = [&](Act &a) { Chain c = chain(a.n); for (Id x : except) if (c.has(x)) return; if (!target || c.has(target)) { f(a); return; } a.each(look); }; for (auto &p : plays) if (!who || p.second->who.get() == who) for (auto &a : p.second->acts) look(*a);
}
static void perform(P p, Node &a, int64_t now) {
    int what = a.type >> 8, scope = a.type & 0xFF; auto ranged = [&](ww::Prop q, float x) { for (auto &r : a.ranges) if (r.what == q) x += between(r.low, r.high); return x; }; int64_t time = frames(std::max(0.f, ranged(ww::TRANSITION, a.whole(ww::TRANSITION)))); Thing *who = scope & 1 ? p->who.get() : nullptr; Id target = scope == 4 || scope == 5 || scope == 8 || scope == 9 ? 0 : a.target;
    float amount = a.base + between(a.low, a.high); auto all = [&](const std::function<void(Changed &)> &f) { uint64_t id = who ? who->id : NOBODY; if (target) f(changes[{target, id}]); else for (auto &c : changes) if (!who || c.first.second == id) f(c.second); };
    switch (what) {
    case 4: case 5: if (auto x = act(a.target, *p, nullptr, now)) { if (time > 0) x->fade = {0, 1, now, time, a.how}; p->acts.push_back(std::move(x)); } break;
    case 0x21: start(a.target, p->who, 0, 0, p); break;
    case 1: those(target, who, a.except, [&](Act &x) { if (x.gone < 0 || x.gone > now + time) x.leave(std::max<int64_t>(time, 480), a.how, now); }); break;
    case 2: those(target, who, a.except, [&](Act &x) { x.paused = true; }); break;
    case 3: those(target, who, a.except, [&](Act &x) { visit(x, [&](Act &y) { y.paused = false; }); if (time > 0) x.fade = {0, 1, now, time, a.how}; }); break;
    case 0x1C: those(target, who, a.except, [](Act &x) { visit(x, [](Act &y) { y.broken = true; }); }); break;
    case 6: all([&](Changed &c) { c.mute.go(0, time, a.how, now); }); break; case 7: all([&](Changed &c) { c.mute.go(1, time, a.how, now); }); break;
    case 8: case 9: case 0xA: case 0xB: case 0xC: case 0xD: { bool pitch = what < 0xA, reset = what & 1; float x = reset ? 0 : amount; if (!reset && a.meaning == 1) if (auto n = node(target)) for (auto &v : n->values) if (v.what == (pitch ? ww::PITCH : ww::VOLUME)) x -= ww::fraction(v.raw); all([&](Changed &c) { auto &g = pitch ? c.cents : c.db; g.go(!reset && a.meaning == 2 ? g.b + x : x, time, a.how, now); }); break; }
    case 0x12: setState(a.group, a.state, now); break; case 0x19: p->who->switches[a.group] = a.state; break;
    case 0x13: case 0x14: { auto &m = who ? who->params : params; auto d = defaults.find(a.target); float base = d == defaults.end() ? 0 : d->second, was = param(a.target, *p->who, nullptr, now); auto &g = m[a.target]; g.a = g.b = was; g.len = 0; g.go(what == 0x14 ? base : a.meaning == 2 ? was + amount : amount, time, a.how, now); break; }
    case 0x1E: those(target, who, a.except, [&](Act &x) { x.seek(amount, a.relative, now); }); break;
    case 0x1D: case 0x1B: for (auto &q : plays) if (q.second->who == p->who) for (auto &x : q.second->acts) if (auto *m = dynamic_cast<Music *>(x.get())) m->trigger(a.target, now); break;
    case 0x22: memories.erase({a.target, p->who->id}); memories.erase({a.target, NOBODY}); break; }
}
static P start(Id event, T who, uint32_t flags, int64_t cookie, P into) {
    auto e = node(event); if (!e || e->kind != ww::EVENT) { static std::set<Id> told; if (told.size() < 40 && told.insert(event).second) say("wwise: there is no event %u in the banks", event); return nullptr; } int64_t now = sound::clock(); static int deep = 0; if (deep > 8) return into; deep++;
    P p = into; if (!p) { p = std::make_shared<Play>(); p->id = ++lastPlay ? lastPlay : ++lastPlay; p->event = event; p->who = std::move(who); p->flags = flags; p->cookie = cookie; p->wants = cookie != 0; plays[p->id] = p; }
    for (Id id : e->actions) if (auto a = node(id); a && a->kind == ww::ACTION) { if (float c = a->get(ww::CHANCE, 100); c < 100 && chance() * 100 >= c) continue; float d = a->whole(ww::DELAY); for (auto &r : a->ranges) if (r.what == ww::DELAY) d += between(r.low, r.high); if (d > 0) p->later.push_back({now + frames(d), a}); else perform(p, *a, now); }
    deep--; return p;
}
static void hook(int len) {
    int64_t now = sound::clock(); sounding.clear(); std::vector<P> l; for (auto &p : plays) l.push_back(p.second);
    for (auto &p : l) {
        for (size_t i = 0; i < p->later.size();) if (p->later[i].at < now + len) { auto a = p->later[i].action; p->later.erase(p->later.begin() + i); perform(p, *a, now); } else i++;
        auto acts = p->acts; for (auto &a : acts) { a->run(now, len); if (a->gone >= 0 && now >= a->gone) a->hush(64, now); }
        if (p->wants && !p->told && p->flags & 8) for (auto &a : p->acts) if (auto *f = dynamic_cast<Leaf *>(a.get()); f && f->begun && f->k.rate > 0) { float ms = f->k.frames * 1000.f / f->k.rate; post(*p, 8, {{"fDuration", bits(f->endless ? 0 : ms)}, {"fEstimatedDuration", bits(f->endless ? 0 : ms)}, {"audioNodeID", f->n->id}, {"mediaID", f->n->media.id}, {"bStreaming", f->n->media.stream != 0}}); p->told = true; }
        p->acts.erase(std::remove_if(p->acts.begin(), p->acts.end(), [](auto &a) { return a->over(); }), p->acts.end()); if (p->acts.empty() && p->later.empty()) { if (p->wants && p->flags & 1) post(*p, 1, {}); plays.erase(p->id); }
    }
    for (auto &b : ducking) for (auto &d : b->ducks) { bool on = sounding.count(b->id); auto &x = ducks[{d.bus, b->id}]; x.volume = d.volume; if (x.on != on) { x.on = on; x.level.go(on ? 1 : 0, frames(on ? d.out : d.in), d.how, now); if (!on) x.level.at += frames(b->recovery); } }
}

// ---- what the game's code sees -------------------------------------------------------------------------------------------------------------
/// An object the game's code holds by its address: fields by name. The first bytes are laid out as older versions read them directly.
struct Box { int64_t raw[8] = {}; std::map<std::string, int64_t> f; float place[9] = {}; std::string text; std::vector<Box *> inside; };
static std::unordered_set<Box *> boxes; static std::vector<Box *> posted, handed;
static Box *box(int64_t p) { auto *b = (Box *)p; return boxes.count(b) ? b : nullptr; } static Box *make() { auto *b = new Box; boxes.insert(b); return b; } static void drop(Box *b) { if (!b || !boxes.erase(b)) return; for (auto *i : b->inside) drop(i); delete b; }
static void post(int64_t cookie, uint32_t type, std::initializer_list<std::pair<const char *, int64_t>> what, const char *text) {
    if (posted.size() > 4000) return; auto *h = make(), *d = make(); h->raw[0] = cookie; h->raw[2] = type; h->f["pPackage"] = cookie; h->f["eType"] = type; h->f["data"] = (int64_t)d; d->f["pCookie"] = cookie; for (auto &w : what) d->f[w.first] = w.second; if (text) { d->text = text; d->f["userCueName"] = d->f["strLabel"] = (int64_t)d->text.c_str(); } posted.push_back(h);
}
static void post(Play &p, uint32_t type, std::initializer_list<std::pair<const char *, int64_t>> what, const char *text) {
    if (!p.wants) return; post(p.cookie, type, what, text); if (posted.empty()) return; auto *h = posted.back(); auto *d = (Box *)h->f["data"]; d->f["gameObjID"] = (int64_t)p.who->id; d->f["playingID"] = p.id; d->f["eventID"] = p.event; h->raw[3] = p.cookie; h->raw[4] = (int64_t)p.who->id; h->raw[5] = (int64_t)((uint64_t)p.event << 32 | p.id);
}
static void forget(const std::function<bool(Box *)> &which) { posted.erase(std::remove_if(posted.begin(), posted.end(), [&](Box *h) { if (!which(h)) return false; drop((Box *)h->f["data"]); drop(h); return true; }), posted.end()); }

/// A call: one letter and one place for each number (i), fraction (f), text (s), address (p, r for one to write to, a for a list).
struct Args {
    const std::string &sig; int64_t *v; int n; char kind(int i) const { return i < n ? sig[i] : 0; } int64_t l(int i) const { return i < n ? v[i] : 0; } int i(int k) const { return (int)l(k); } Id u(int k) const { return (Id)l(k); } float f(int k) const { float x = 0; if (k < n) memcpy(&x, &v[k], 4); return x; }
    const char *s(int k) const { auto *p = (const char *)l(k); return kind(k) == 's' && p ? p : ""; } Id id(int k) const { return kind(k) == 's' ? ww::hash(s(k)) : u(k); } uint64_t who(int k) const { return k >= n || v[k] == -1 || v[k] == 0xFFFFFFFFll ? NOBODY : (uint64_t)v[k]; }
    template <class X> void out(int k, X x) const { if ((kind(k) == 'r' || kind(k) == 'p' || kind(k) == 'a') && l(k)) memcpy((void *)l(k), &x, sizeof x); } int find(char c, int from = 0) const { for (int k = from; k < n; k++) if (sig[k] == c) return k; return n; }
};
using Call = std::function<int64_t(Args &)>; struct Entry { Call call; std::string sig; }; static std::deque<Entry> entries;
static Place placeOf(const float *p, const float *front, const float *top) { Place x; x.at = {p[0], p[1], p[2]}; if (front) x.ahead = {front[0], front[1], front[2]}; if (top) x.up = {top[0], top[1], top[2]}; return x; }
static std::vector<P> of(const std::function<bool(Play &)> &f) { std::vector<P> l; for (auto &p : plays) if (f(*p.second)) l.push_back(p.second); return l; }
static void onEach(const std::vector<P> &l, int what, int64_t time, uint32_t how) { int64_t now = sound::clock(); for (auto &p : l) { if (what == 0) p->later.clear(); for (auto &a : p->acts) switch (what) { case 0: if (a->gone < 0 || a->gone > now + time) a->leave(std::max<int64_t>(time, 480), how, now); break; case 1: a->paused = true; break; case 2: visit(*a, [](Act &x) { x.paused = false; }); if (time > 0) a->fade = {0, 1, now, time, how}; break; case 3: visit(*a, [](Act &x) { x.broken = true; }); } } }
static void setParam(std::map<Id, Glide> &m, Id id, float v, int ms, uint32_t how, float was) { auto it = m.find(id); auto &g = m[id]; if (it == m.end()) g.a = g.b = was; g.go(v, frames(std::max(0, ms)), how, sound::clock()); }
static int64_t loaded(Args &a, int r, int after) {   // `r`: how it went; tells the game right away or by a call back
    int p = a.find('p', after); if (a.kind(p) == 'p' && a.kind(p + 1) == 'p') { int o = a.find('r', p); Id id = 0; if (o < a.n) memcpy(&id, (void *)a.l(o), 4); post(a.l(p + 1), 0x40000000, {{"bankID", id}, {"loadResult", r}, {"inMemoryBankPtr", a.kind(0) == 'p' ? a.l(0) : 0}}, nullptr); return 1; } return r;
}
static int unload(Id id) {
    for (size_t i = 0; i < banks.size(); i++) if (banks[i]->id == id || ww::hash(banks[i]->name.c_str()) == id) { if (--banks[i]->uses > 0) return 1; banks.erase(banks.begin() + i); collect(); int64_t now = sound::clock(); for (auto &p : plays) for (auto &a : p.second->acts) if (!node(a->n->id)) a->leave(480, 4, now); return 1; } return 1;
}
static bool running = false;
static const std::map<std::string, Call> &table() {
    static const Call fine = [](Args &) -> int64_t { return 1; }; static const std::map<std::string, Call> t = {
        {"Init", [](Args &) -> int64_t { static bool once = false; if (!once) { once = true; every(hook); } open(); running = true; return 1; }}, {"InitSpatialAudio", fine}, {"InitCommunication", fine}, {"IsInitialized", [](Args &) -> int64_t { return running; }}, {"RenderAudio", fine}, {"RegisterSpatialAudioListener", fine}, {"UnregisterSpatialAudioListener", fine}, {"AkCallbackSerializer_Init", fine}, {"ClearPreparedEvents", fine}, {"SetDecodedBankPath", fine}, {"PrepareEvent", fine}, {"PrepareGameSyncs", fine},
        {"Term", [](Args &) -> int64_t { plays.clear(); running = false; return 0; }}, {"GetMajorMinorVersion", [](Args &) -> int64_t { return 2019 << 16 | 2; }}, {"GetSubminorBuildVersion", [](Args &) -> int64_t { return 0; }}, {"GetSampleRate", [](Args &) -> int64_t { return RATE; }}, {"GetIDFromString", [](Args &a) -> int64_t { return a.id(0); }},
        {"Suspend", [](Args &) -> int64_t { sound::pause(true); return 1; }}, {"WakeupFromSuspend", [](Args &) -> int64_t { sound::pause(false); return 1; }}, {"SetBasePath", [](Args &a) -> int64_t { folders.assign(1, a.s(0)); return 1; }}, {"AddBasePath", [](Args &a) -> int64_t { folders.push_back(a.s(0)); return 1; }},
        {"SetCurrentLanguage", [](Args &a) -> int64_t { language = a.s(0); return 1; }}, {"GetCurrentLanguage", [](Args &) -> int64_t { static std::vector<uint16_t> w; w.assign(language.begin(), language.end()); w.push_back(0); return (int64_t)w.data(); }}, {"LoadFilePackage", [](Args &a) -> int64_t { a.out(1, a.id(0)); return package(a.s(0)); }},
        {"LoadBank", [](Args &a) -> int64_t { Id id = 0; int r; int o = a.find('r'); if (a.kind(0) == 's') r = bank(a.s(0), &id); else if (a.kind(0) == 'p' && a.l(0)) { File f; f.memory = std::make_shared<std::vector<uint8_t>>((uint8_t *)a.l(0), (uint8_t *)a.l(0) + a.u(1)); f.size = a.u(1); r = take(f, "in memory", &id); } else { auto it = packedBanks.find(id = a.u(0)); r = it != packedBanks.end() ? take(it->second, std::to_string(id), &id) : bank(std::to_string(id), nullptr); } if (o < a.n) a.out(o, id); return loaded(a, r, 1); }},
        {"UnloadBank", [](Args &a) -> int64_t { int r = unload(a.id(0)); if (a.kind(2) == 'p' && a.kind(3) == 'p' && a.l(3)) post(a.l(3), 0x40000000, {{"bankID", a.id(0)}, {"loadResult", r}, {"inMemoryBankPtr", a.l(1)}}, nullptr); return r; }}, {"ClearBanks", [](Args &) -> int64_t { plays.clear(); banks.clear(); collect(); return 1; }},
        {"PrepareBank", [](Args &a) -> int64_t { return a.i(0) == 1 || a.kind(1) != 's' ? 1 : bank(a.s(1), nullptr); }}, {"LoadAndDecodeBank", [](Args &a) -> int64_t { Id id = 0; int r = bank(a.s(0), &id); a.out(2, id); return r; }},
        {"PostEvent", [](Args &a) -> int64_t { auto p = start(a.id(0), thing(a.who(1)), a.u(2), a.kind(4) == 'p' && a.u(2) ? a.l(4) : 0, nullptr); return p ? p->id : 0; }}, {"PostEventOnRoom", [](Args &a) -> int64_t { auto p = start(a.id(0), thing(a.who(1)), a.u(2), a.kind(4) == 'p' && a.u(2) ? a.l(4) : 0, nullptr); return p ? p->id : 0; }},
        {"ExecuteActionOnEvent", [](Args &a) -> int64_t { Id e = a.id(0); uint64_t who = a.who(2); Id id = a.u(5); onEach(of([&](Play &p) { return p.event == e && (who == NOBODY || p.who->id == who) && (!id || p.id == id); }), a.i(1), frames(a.i(3)), a.n > 4 ? a.u(4) : 4); return 1; }}, {"ExecuteActionOnPlayingID", [](Args &a) -> int64_t { Id id = a.u(1); onEach(of([&](Play &p) { return p.id == id; }), a.i(0), frames(a.i(2)), a.n > 3 ? a.u(3) : 4); return 1; }},
        {"StopPlayingID", [](Args &a) -> int64_t { Id id = a.u(0); onEach(of([&](Play &p) { return p.id == id; }), 0, frames(a.i(1)), a.n > 2 ? a.u(2) : 4); return 1; }}, {"StopAll", [](Args &a) -> int64_t { uint64_t who = a.who(0); onEach(of([&](Play &p) { return who == NOBODY || p.who->id == who; }), 0, 0, 4); return 1; }},
        {"SeekOnEvent", [](Args &a) -> int64_t { Id e = a.id(0), id = a.u(4); uint64_t who = a.who(1); bool part = a.kind(2) == 'f'; for (auto &p : of([&](Play &p) { return p.event == e && (who == NOBODY || p.who->id == who) && (!id || p.id == id); })) for (auto &x : p->acts) x->seek(part ? a.f(2) : a.i(2), part, sound::clock()); return 1; }},
        {"PostTrigger", [](Args &a) -> int64_t { uint64_t who = a.who(1); for (auto &p : plays) if (who == NOBODY || p.second->who->id == who) for (auto &x : p.second->acts) if (auto *m = dynamic_cast<Music *>(x.get())) m->trigger(a.id(0), sound::clock()); return 1; }},
        {"SetState", [](Args &a) -> int64_t { setState(a.id(0), a.id(1), sound::clock()); return 1; }}, {"SetSwitch", [](Args &a) -> int64_t { thing(a.who(2))->switches[a.id(0)] = a.id(1); return 1; }}, {"GetState", [](Args &a) -> int64_t { a.out(1, states[a.id(0)].to); return 1; }}, {"GetSwitch", [](Args &a) -> int64_t { a.out(2, chosen({a.id(0), false}, *thing(a.who(1)), nullptr, sound::clock())); return 1; }},
        {"SetRTPCValue", [](Args &a) -> int64_t { Id id = a.id(0); uint64_t who = a.who(2); auto t = who == NOBODY ? nullptr : thing(who); setParam(t ? t->params : params, id, a.f(1), a.i(3), a.n > 4 ? a.u(4) : 4, t ? param(id, *t, nullptr, sound::clock()) : defaults.count(id) ? defaults[id] : 0); return 1; }},
        {"SetRTPCValueByPlayingID", [](Args &a) -> int64_t { Id id = a.id(0); if (auto it = plays.find(a.u(2)); it != plays.end()) setParam(it->second->params, id, a.f(1), a.i(3), a.n > 4 ? a.u(4) : 4, param(id, *it->second->who, nullptr, sound::clock())); return 1; }}, {"ResetRTPCValue", [](Args &a) -> int64_t { uint64_t who = a.who(1); (who == NOBODY ? params : thing(who)->params).erase(a.id(0)); return 1; }},
        {"GetRTPCValue", [](Args &a) -> int64_t { int o = a.find('r'); auto it = plays.find(a.u(2)); a.out(o, param(a.id(0), *thing(a.who(1)), it == plays.end() ? nullptr : it->second.get(), sound::clock())); return 1; }},
        {"RegisterGameObjInternal", [](Args &a) -> int64_t { thing(a.who(0)); return 1; }}, {"RegisterGameObjInternal_WithName", [](Args &a) -> int64_t { thing(a.who(0)); return 1; }}, {"RegisterGameObj", [](Args &a) -> int64_t { thing(a.who(0)); return 1; }}, {"UnregisterGameObjInternal", [](Args &a) -> int64_t { things.erase(a.who(0)); return 1; }}, {"UnregisterGameObj", [](Args &a) -> int64_t { things.erase(a.who(0)); return 1; }}, {"UnregisterAllGameObj", [](Args &) -> int64_t { things.clear(); return 1; }},
        {"SetObjectPosition", [](Args &a) -> int64_t { auto t = thing(a.who(0)); float v[9] = {0, 0, 0, 0, 0, 1, 0, 1, 0}; if (auto *b = box(a.l(1)); a.kind(1) == 'p' && b) memcpy(v, b->place, sizeof v); else for (int i = 0; i < 9 && a.kind(i + 1) == 'f'; i++) v[i] = a.f(i + 1); t->at = placeOf(v, v + 3, v + 6); t->more.clear(); t->placed = true; return 1; }},
        {"SetListenerPosition", [](Args &a) -> int64_t { if (a.kind(8) != 'f') return 1; float v[9]; for (int i = 0; i < 9; i++) v[i] = a.f(i); uint64_t id = 0xFFFFFFFF00000000ull + a.u(9); auto t = thing(id); t->at = placeOf(v + 6, v, v + 3); t->placed = true; if (std::find(ears.begin(), ears.end(), id) == ears.end()) ears.push_back(id); return 1; }},
        {"SetMultiplePositions", [](Args &a) -> int64_t { auto t = thing(a.who(0)); auto *v = (const float *)a.l(1); int n = std::clamp(a.i(2), 0, 1000); t->more.clear(); if (a.kind(1) == 'p' && v && !box(a.l(1))) for (int i = 0; i < n; i++, v += 9) t->more.push_back(placeOf(v + 6, v, v + 3)); if (!t->more.empty()) { t->at = t->more[0]; t->placed = true; } return 1; }},
        {"AddDefaultListener", [](Args &a) -> int64_t { auto id = a.who(0); if (std::find(ears.begin(), ears.end(), id) == ears.end()) ears.push_back(id); return 1; }}, {"RemoveDefaultListener", [](Args &a) -> int64_t { ears.erase(std::remove(ears.begin(), ears.end(), a.who(0)), ears.end()); return 1; }}, {"SetDefaultListeners", [](Args &a) -> int64_t { auto *l = (const uint64_t *)a.l(0); ears.clear(); if (l) ears.assign(l, l + std::min(a.u(1), 64u)); return 1; }},
        {"SetListeners", [](Args &a) -> int64_t { auto t = thing(a.who(0)); auto *l = (const uint64_t *)a.l(1); t->ears.clear(); t->ownEars = true; if (l) t->ears.assign(l, l + std::min(a.u(2), 64u)); return 1; }}, {"AddListener", [](Args &a) -> int64_t { auto t = thing(a.who(0)); if (!t->ownEars) t->ears = ears; t->ownEars = true; t->ears.push_back(a.who(1)); return 1; }}, {"RemoveListener", [](Args &a) -> int64_t { auto t = thing(a.who(0)); if (!t->ownEars) t->ears = ears; t->ownEars = true; t->ears.erase(std::remove(t->ears.begin(), t->ears.end(), a.who(1)), t->ears.end()); return 1; }},
        {"ResetListenersToDefault", [](Args &a) -> int64_t { auto t = thing(a.who(0)); t->ownEars = false; t->ears.clear(); return 1; }}, {"SetGameObjectOutputBusVolume", [](Args &a) -> int64_t { thing(a.who(0))->gain = std::max(0.f, a.f(a.kind(1) == 'f' ? 1 : 2)); return 1; }}, {"SetScalingFactor", [](Args &a) -> int64_t { thing(a.who(0))->scale = a.f(1); return 1; }}, {"SetAttenuationScalingFactor", [](Args &a) -> int64_t { thing(a.who(0))->scale = a.f(1); return 1; }},
        {"GetSourcePlayPosition", [](Args &a) -> int64_t { auto it = plays.find(a.u(0)); if (it == plays.end()) return 2; for (auto &x : it->second->acts) if (double ms = x->position(audible()); ms >= 0) { a.out(1, (int32_t)ms); return 1; } return 2; }},
        {"GetPlayingSegmentInfo", [](Args &a) -> int64_t { auto it = plays.find(a.u(0)); auto *b = box(a.l(1)); if (it == plays.end() || !b) return 2; for (auto &x : it->second->acts) if (auto *m = dynamic_cast<Music *>(x.get()); m && m->cur) { auto &c = *m->cur; b->f["iCurrentPosition"] = (int64_t)(c.at(audible()) - c.entry); b->f["iPreEntryDuration"] = (int64_t)c.entry; b->f["iActiveDuration"] = (int64_t)(c.exit - c.entry); b->f["iPostExitDuration"] = (int64_t)(c.length - c.exit); b->f["fBeatDuration"] = bits((float)(c.beat / 1000)); b->f["fBarDuration"] = bits((float)(c.bar / 1000)); b->f["fGridDuration"] = bits((float)(c.grid / 1000)); b->f["fGridOffset"] = bits((float)(c.gridAt / 1000)); return 1; } return 2; }},
        {"GetPlayingIDsFromGameObject", [](Args &a) -> int64_t { auto l = of([&](Play &p) { return p.who->id == a.who(0); }); auto *n = (uint32_t *)a.l(1); auto *o = (uint32_t *)a.l(2); if (!n) return 31; if (o) for (size_t i = 0; i < std::min<size_t>(*n, l.size()); i++) o[i] = l[i]->id; *n = o ? std::min<uint32_t>(*n, (uint32_t)l.size()) : (uint32_t)l.size(); return 1; }},
        {"GetEventIDFromPlayingID", [](Args &a) -> int64_t { auto it = plays.find(a.u(0)); return it == plays.end() ? 0 : it->second->event; }}, {"GetGameObjectFromPlayingID", [](Args &a) -> int64_t { auto it = plays.find(a.u(0)); return it == plays.end() ? -1 : (int64_t)it->second->who->id; }},
        {"AkCallbackSerializer_Lock", [](Args &) -> int64_t { for (auto *h : handed) { drop((Box *)h->f["data"]); drop(h); } handed.swap(posted); posted.clear(); for (size_t i = 0; i < handed.size(); i++) handed[i]->raw[1] = handed[i]->f["pNext"] = i + 1 < handed.size() ? (int64_t)handed[i + 1] : 0; return handed.empty() ? 0 : (int64_t)handed[0]; }},
        {"AkCallbackSerializer_Unlock", [](Args &) -> int64_t { for (auto *h : handed) { drop((Box *)h->f["data"]); drop(h); } handed.clear(); return 0; }}, {"AkSerializedCallbackHeader_GetData", [](Args &a) -> int64_t { auto *b = box(a.l(0)); return b ? b->f["data"] : 0; }},
        {"CancelEventCallback", [](Args &a) -> int64_t { Id id = a.u(0); if (auto it = plays.find(id); it != plays.end()) it->second->wants = false; forget([&](Box *h) { return ((Box *)h->f["data"])->f["playingID"] == id; }); return 0; }}, {"CancelEventCallbackCookie", [](Args &a) -> int64_t { int64_t c = a.l(0); for (auto &p : plays) if (p.second->cookie == c) p.second->wants = false; forget([&](Box *h) { return h->raw[0] == c; }); return 0; }}, {"CancelBankCallbackCookie", [](Args &a) -> int64_t { int64_t c = a.l(0); forget([&](Box *h) { return h->raw[0] == c; }); return 0; }},
        {"AkTransform_Set", [](Args &a) -> int64_t { if (auto *b = box(a.l(0))) for (int i = 0; i < 9 && a.kind(i + 1) == 'f'; i++) b->place[i] = a.f(i + 1); return 0; }}, {"AkTransform_SetPosition", [](Args &a) -> int64_t { if (auto *b = box(a.l(0))) for (int i = 0; i < 3; i++) b->place[i] = a.f(i + 1); return 0; }}, {"AkTransform_SetOrientation", [](Args &a) -> int64_t { if (auto *b = box(a.l(0))) for (int i = 0; i < 6; i++) b->place[i + 3] = a.f(i + 1); return 0; }}};
    return t;
}
/// The function a game's code calls, by its name without the wrapper's marks; -1 if there is nothing to be done for it, so that it is asked for only once.
static int64_t lookup(std::string name, std::string sig) {
    char gives = sig.empty() ? 'v' : sig[0]; if (!sig.empty()) sig.erase(0, 1);
    if (name.compare(0, 7, "CSharp_") == 0) name = name.substr(7); if (auto o = name.find("__SWIG_"); o != std::string::npos) name.resize(o); auto ends = [&](const char *e) { size_t n = strlen(e); return name.size() > n && !name.compare(name.size() - n, n, e); }; auto add = [&](Call c) -> int64_t { entries.push_back({std::move(c), sig}); return (int64_t)entries.size(); };
    if (name == "LoadBankMemoryView" || name == "LoadBankMemoryCopy" || name == "LoadAndDecodeBankFromMemory") name = "LoadBank"; auto &t = table(); if (auto it = t.find(name); it != t.end()) return add(it->second);
    if (ends("_SWIGUpcast")) return add([](Args &a) -> int64_t { return a.l(0); }); if (name.compare(0, 4, "new_") == 0) return add([](Args &a) -> int64_t { auto *b = make(); for (int i = 0; i < 9 && a.kind(i) == 'f'; i++) b->place[i] = a.f(i); return (int64_t)b; }); if (name.compare(0, 7, "delete_") == 0) return add([](Args &a) -> int64_t { auto *b = box(a.l(0)); if (b && std::find(handed.begin(), handed.end(), b) == handed.end()) drop(b); return 0; });
    if (ends("_GetSizeOf")) return add([](Args &) -> int64_t { return 256; }); size_t o = name.find('_'); if (o == std::string::npos) return -1;
    if (ends("_get")) {   // a setting that is an object of its own comes into being when it is first asked for; one that is a text or an address stays empty
        std::string f = name.substr(o + 1, name.size() - o - 5); bool object = gives == 'p' && !(f[0] == 'p' && f.size() > 1 && isupper(f[1])); for (auto *no : {"sz", "str", "Ptr", "ame", "essage", "abel"}) if (f.find(no) != std::string::npos) object = false;
        return add([f, object](Args &a) -> int64_t { auto *b = box(a.l(0)); if (!b) return 0; auto it = b->f.find(f); if (it != b->f.end()) return it->second; if (!object) return 0; auto *i = make(); b->inside.push_back(i); return b->f[f] = (int64_t)i; });
    }
    if (ends("_set")) { std::string f = name.substr(o + 1, name.size() - o - 5); return add([f](Args &a) -> int64_t { if (auto *b = box(a.l(0)); b && a.n == 2 && a.kind(1) != 's') b->f[f] = a.l(1); return 0; }); }
    return -1;
}
}
/// The bridge asks once for each function (its name and the kinds of what it gives and takes) and then calls it by the number it got, with everything it takes in a row of 8 bytes each.
FN int64_t unidroid_wwise_find(const char *name, const char *sig, int64_t, int64_t) { Lock g(sound::lock); return lookup(name ? name : "", sig ? sig : ""); }
FN int64_t unidroid_wwise(int64_t which, int64_t *row, int64_t, int64_t) { Lock g(sound::lock); if (which < 1 || which > (int64_t)entries.size()) return 0; auto &e = entries[(size_t)which - 1]; Args a{e.sig, row, (int)e.sig.size()}; return e.call(a); }
