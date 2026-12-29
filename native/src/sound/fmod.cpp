// fmod.cpp : answers to the functions a game calls in FMOD Studio's library, and plays the events of its banks (bank.cpp) on the mixer.
// Written from the public function names and descriptions and from what is in the banks; nothing of FMOD's own code is in it.
// Left out: effects (reverb, echo, filters), snapshots, sounds a game hands over itself, and calls back into the game.
#include "bank.h"
#include "space.h"
#include <map>
#include <set>
#include <strings.h>
#include <unordered_set>
#define FN extern "C" __attribute__((visibility("default")))
#define LOG sound::say
using namespace fmodbank;
namespace {
constexpr uint32_t id4(const char (&s)[5]) { return (uint8_t)s[0] | (uint8_t)s[1] << 8 | (uint8_t)s[2] << 16 | (uint32_t)(uint8_t)s[3] << 24; }
enum { OK = 0, FILE_NOTFOUND = 18, FORMAT = 19, INVALID_HANDLE = 30, INVALID_PARAM = 31, ALREADY_LOADED = 70, EVENT_NOTFOUND = 74 };
enum { PLAYING = 0, SUSTAINING = 1, STOPPED = 2, STARTING = 3, STOPPING = 4 };
using Lock = std::lock_guard<std::recursive_mutex>;
constexpr float SEMIS = 24;   // a pitch in a curve goes from -1 to 1 and means two octaves

using sound::Vec; using sound::Place;

struct Loaded { Bank bank; sound::File file; std::vector<sound::File> parts; std::string path; void *data = nullptr; };
struct Instance;
struct Description { const Event *e; Loaded *in; const Timeline *line = nullptr; std::vector<const Layout *> sheets; std::vector<const Param *> params; std::vector<const Transition *> jumps; bool space = false, once = true, snapshot = false; float near = 1, far = 20; int curve = 0; int64_t length = 0; std::vector<Instance *> living; void *data = nullptr; std::string path; };
struct BusState { Guid id; float volume = 1; bool mute = false, paused = false; std::string path; };
struct Knob { float want, now; };

struct Play {   // an instrument that sounds
    const Instrument *put = nullptr; std::vector<const Instrument *> chain; const Instrument *leaf = nullptr; Box box; bool locked = false, sheet = false, over = false, sequence = false; int next = 0, loops = 0; float volume = 0, pitch = 0;   // decibels and half tones, fixed when it starts
    sound::V v; Instance *child = nullptr; int64_t age = 0, released = -1, silence = 0;
};
struct Instance {
    Description *d; int state = STOPPED; double at = 0; float volume = 1, pitch = 1; bool paused = false, freed = false, dead = false; int keys = 0, waited = 0; std::vector<std::unique_ptr<Play>> plays; Map<Knob> knobs; std::unordered_set<const void *> inside; Map<float> chance; std::map<const Instrument *, std::pair<int, int>> turn; Place where; float near = -1, far = -1;
    std::vector<std::unique_ptr<Play>> ahead; int64_t aheadOf = -1; Instance *parent = nullptr; float above = 1, abovePitch = 0; void *data = nullptr; int64_t age = 0, off = -1;
    ~Instance();
};

struct World {
    std::vector<std::unique_ptr<Loaded>> banks; Map<std::string> names; std::unordered_map<std::string, Guid> ids; Map<std::unique_ptr<Description>> events; Map<const Bus *> buses; Map<BusState> states; Map<const Vca *> vcas; Map<std::vector<const Vca *>> vcaOf; Map<BusState> vcaStates;
    Map<const Instrument *> instruments; Map<std::pair<const Wave *, Loaded *>> waves; Map<const Param *> params; Map<const Curve *> curves; Map<std::vector<const Controller *>> controllers; Map<std::vector<const Modulator *>> modulators; Map<const Effect *> effects; Map<bool> lines;
    Map<float> global; std::vector<std::unique_ptr<Instance>> instances; std::unordered_set<const void *> living; std::vector<Place> ears{1}; int earCount = 1; uint32_t version = 0; bool on = false; void *data = nullptr; std::map<const Instrument *, int> turns;
} W;
static int systemHandle, coreHandle;
static std::string lower(const char *s) { std::string r = s ? s : ""; for (char &c : r) c = (char)tolower((unsigned char)c); return r; }
static float dice() { static uint32_t x = 2463534242u ^ (uint32_t)time(nullptr); x ^= x << 13; x ^= x >> 17; x ^= x << 5; return (float)(x >> 8) / (1 << 24); }
template <class T> static T *living(void *p) { return p && W.living.count(p) ? (T *)p : nullptr; }

// ---- what is loaded -------------------------------------------------------------------------------------------------------
static void link() {
    W.buses.clear(); W.vcas.clear(); W.vcaOf.clear(); W.instruments.clear(); W.waves.clear(); W.params.clear(); W.curves.clear(); W.controllers.clear(); W.modulators.clear(); W.effects.clear(); W.lines.clear(); W.names.clear(); W.ids.clear();
    for (auto &l : W.banks) {
        Bank &b = l->bank; for (size_t i = 0; i < b.names.ids.size(); i++) { std::string n = name(b.names, i); W.names[b.names.ids[i]] = n; W.ids[lower(n.c_str())] = b.names.ids[i]; }
        for (auto &[g, x] : b.buses) { W.buses[g] = &x; W.states[g].id = g; } for (auto &[g, x] : b.vcas) { W.vcas[g] = &x; W.vcaStates[g].id = g; for (auto &s : x.strips) W.vcaOf[s].push_back(&x); } for (auto &[g, x] : b.instruments) W.instruments[g] = &x; for (auto &[g, x] : b.waves) W.waves[g] = {&x, l.get()}; for (auto &[g, x] : b.params) W.params[g] = &x;
        for (auto &[g, x] : b.curves) W.curves[g] = &x; for (auto &[g, x] : b.controllers) W.controllers[x.owner].push_back(&x); for (auto &[g, x] : b.modulators) W.modulators[x.owner].push_back(&x); for (auto &[g, x] : b.effects) W.effects[g] = &x; for (auto &[g, x] : b.timelines) W.lines[g] = true;
    }
    for (auto &[g, x] : W.buses) for (auto &v : x->strip.vcas) if (W.vcas.count(v)) { auto &l = W.vcaOf[g]; if (std::find(l.begin(), l.end(), W.vcas[v]) == l.end()) l.push_back(W.vcas[v]); }
    for (auto &[g, s] : W.states) if (W.names.count(g)) s.path = W.names[g]; for (auto &[g, s] : W.vcaStates) if (W.names.count(g)) s.path = W.names[g];
    for (auto &l : W.banks) for (auto &[g, e] : l->bank.events) {
        auto &d = W.events[g]; if (!d) { d = std::make_unique<Description>(); W.living.insert(d.get()); } auto keep = d->living; auto data = d->data; Description n; n.living = keep; n.data = data; n.e = &e; n.in = l.get(); n.path = W.names.count(g) ? W.names[g] : ""; n.snapshot = (bool)e.snapshot;
        auto t = l->bank.timelines.find(e.timeline); if (t != l->bank.timelines.end()) { n.line = &t->second; for (auto *x : {&n.line->locked, &n.line->free}) for (auto &b : *x) n.length = std::max(n.length, (int64_t)b.start + b.length); for (auto &[i, j] : l->bank.transitions) for (auto &m : n.line->markers) if (m.id == j.to) { n.jumps.push_back(&j); if (j.start == j.end && j.chance >= 100 && j.when.empty() && j.ranges.empty()) n.once = false; } }
        std::function<void(const Guid &, int)> look = [&](const Guid &i, int k) { auto it = W.instruments.find(i); if (it == W.instruments.end() || k > 8) return; if (it->second->loops < 0) n.once = false; for (auto &x : it->second->list) look(x.first, k + 1); };
        if (n.line) for (auto *x : {&n.line->locked, &n.line->free}) for (auto &b : *x) look(b.what, 0); for (auto &x : e.direct) look(x, 0);
        for (auto &y : e.layouts) { auto it = l->bank.layouts.find(y); if (it == l->bank.layouts.end()) continue; n.sheets.push_back(&it->second); auto p = W.params.find(it->second.param); if (p != W.params.end()) n.params.push_back(p->second); for (auto &i : it->second.instruments) look(i, 0); for (auto &i : it->second.boxes) look(i.what, 0); }
        if (e.near >= 0) { n.near = e.near; n.far = e.far; } if (e.flags & 0x20) n.space = true;
        for (auto &m : {e.master, e.input}) { auto b = W.buses.find(m); if (b != W.buses.end()) for (auto *q : {&b->second->before, &b->second->after}) for (auto &f : *q) { auto x = W.effects.find(f); if (x == W.effects.end()) continue; auto &v = x->second->values; if (x->second->kind == (int)id4("BEFB") && x->second->type == 0x1b) { n.space = true; if (v.size() > 13) { n.curve = (int)v[11].second; if (e.near < 0) { n.near = v[12].second; n.far = v[13].second; } } } if (x->second->plugin.find("Spatial") != std::string::npos || x->second->plugin.find("Source") != std::string::npos) n.space = true; } }
        *d = n;
    }
}

// ---- conditions, curves, parts of chance ------------------------------------------------------------------------------------
static float value(Instance *i, const Guid &p) {
    for (Instance *x = i; x; x = x->parent) { auto k = x->knobs.find(p); if (k != x->knobs.end()) return k->second.now; } auto g = W.global.find(p); if (g != W.global.end()) return g->second;
    auto it = W.params.find(p); if (it == W.params.end()) return 0; const Param &q = *it->second;
    if (q.type && i) { Instance *r = i; while (r->parent) r = r->parent; float best = 1e9f; for (int e = 0; e < W.earCount; e++) { Vec v = r->where.at - W.ears[e].at; best = std::min(best, sqrtf(dot(v, v))); } if (q.type == 1) return std::clamp(best, q.low, q.high); if (q.type == 9) { float n = r->near >= 0 ? r->near : r->d->near, f = r->far >= 0 ? r->far : r->d->far; return std::clamp((best - n) / std::max(.001f, f - n), q.low, q.high); } }
    return q.first;
}
static bool within(Instance *i, const Guid &p, float low, float high) { float v = value(i, p); auto it = W.params.find(p); return v >= low && (v < high || (v == high && (low == high || (it != W.params.end() && high >= it->second->high)))); }
static bool holds(Instance *i, const std::vector<Step> &w) {   // different parameters must all fit, for one of them any range will do
    std::vector<std::pair<Guid, bool>> r; Guid p; for (auto &s : w) { if (s.kind == 0x11) p = s.id; else if (s.kind == 0x20 && p) { bool ok = within(i, p, s.low, s.high); auto it = std::find_if(r.begin(), r.end(), [&](auto &x) { return x.first == p; }); if (it == r.end()) r.push_back({p, ok}); else it->second |= ok; } }
    return std::all_of(r.begin(), r.end(), [](auto &x) { return x.second; });
}
static float along(const Curve &c, float x, bool ticks) {
    auto &p = c.points; if (p.empty()) return 0; auto X = [&](size_t i) { if (!ticks) return p[i].x; uint32_t u; memcpy(&u, &p[i].x, 4); return (float)u; }; if (x <= X(0)) return p[0].y; if (x >= X(p.size() - 1)) return p.back().y;
    size_t i = 1; while (i < p.size() && X(i) < x) i++; float a = X(i - 1), b = X(i), t = b > a ? (x - a) / (b - a) : 1, s = p[i - 1].shape; if (p[i - 1].type == 2) t = 0; else if (s != 0) t = s > 0 ? powf(t, 1 + s * 3) : 1 - powf(1 - t, 1 - s * 3); return p[i - 1].y + (p[i].y - p[i - 1].y) * t;
}
/// What curves and modulators add to a property of one thing; for `4`, the fade at the ends of an instrument, a factor.
static float moved(Instance *i, const Guid &owner, int property, const Play *play) {
    float r = property == 4 ? 1 : 0; auto c = W.controllers.find(owner); if (c != W.controllers.end()) for (auto *q : c->second) if (q->property == property) { auto k = W.curves.find(q->curve); if (k == W.curves.end()) continue; auto &o = k->second->owner; bool line = W.lines.count(o); float y = along(*k->second, line ? (float)i->at : value(i, o), line); if (property == 4) r *= y; else r += property == 1 ? y * SEMIS : y; }
    if (property == 4) return r; auto m = W.modulators.find(owner); if (m != W.modulators.end()) for (auto *q : m->second) if (q->property == property) {
        if (q->type == 1) { auto [it, fresh] = i->chance.try_emplace(q->id, 0.f); if (fresh) it->second = dice(); r += property == 1 ? (it->second * 2 - 1) * q->a[0] / 100 * SEMIS : q->kind == 1 || property == 0 ? -it->second * q->a[0] : 0; }
        else if (q->type == 0 && property == 0) {
            float t = (float)(play ? play->age : i->age) / (sound::RATE / 1000), off = play ? (play->released < 0 ? -1 : (float)(play->age - play->released) / (sound::RATE / 1000)) : i->off < 0 ? -1 : (float)(i->age - i->off) / (sound::RATE / 1000);
            auto level = [&](float t) { float a = sound::db(q->a[0]), p = sound::db(q->a[1]), s = sound::db(q->a[2]); if (t < q->a[3]) return a + (p - a) * t / q->a[3]; t -= q->a[3]; if (t < q->a[4]) return p; t -= q->a[4]; if (t < q->a[5]) return p + (s - p) * t / q->a[5]; return s; };
            float g = off < 0 ? level(t) : level(t - off) * std::max(0.f, q->a[6] > 0 ? 1 - off / q->a[6] : 0); r += g > .0001f ? 20 * log10f(g) : -80;
        }
    }
    return r;
}
static float release(const Guid &owner) { float r = 0; auto m = W.modulators.find(owner); if (m != W.modulators.end()) for (auto *q : m->second) if (q->type == 0 && q->property == 0) r = std::max(r, q->a[6]); return r; }

/// How much of a sound that enters a bus reaches the ears: its fader, its VCAs, what the game set, the buses behind it and the shares it sends elsewhere.
static float reaches(Instance *i, const Guid &g, int depth, float *pitch) {
    auto it = W.buses.find(g); if (it == W.buses.end() || depth > 20) return 1; const Bus &b = *it->second; float rest = 1, sum = 0;
    auto pass = [&](const std::vector<Guid> &l) { for (auto &f : l) { auto e = W.effects.find(f); if (e == W.effects.end() || e->second->flags & 1) continue; const Effect &x = *e->second; if (x.kind == (int)id4("SEFB")) { float level = x.level + moved(i, f, 0, nullptr); if (level > -80 && x.to != g) sum += rest * sound::db(level) * reaches(i, x.to, depth + 1, nullptr); } else if (x.type == 0x13 && x.kind == (int)id4("BEFB") && x.values.size() > 12) rest *= sound::db(x.values[12].second); } };
    pass(b.before); rest *= sound::db(b.strip.volume + moved(i, g, 0, nullptr)); if (pitch) *pitch += b.strip.pitch + moved(i, g, 1, nullptr);
    auto s = W.states.find(g); if (s != W.states.end()) rest *= s->second.mute ? 0 : s->second.volume; auto v = W.vcaOf.find(g); if (v != W.vcaOf.end()) for (auto *x : v->second) rest *= sound::db(x->strip.volume) * W.vcaStates[x->id].volume;
    pass(b.after); if (rest > 0) sum += rest * (b.to ? reaches(i, b.to, depth + 1, pitch) : 1); return sum;
}
static bool halted(Instance *i) { if (i->paused) return true; Guid g = i->d->e->input; for (int k = 0; g && k < 20; k++) { auto s = W.states.find(g); if (s != W.states.end() && s->second.paused) return true; auto b = W.buses.find(g); if (b == W.buses.end()) break; g = b->second->to; } return false; }

// ---- playing ------------------------------------------------------------------------------------------------------------------
static void stop(Instance *i, bool now); static Instance *create(Description *d);
static void silence(Play &p, int64_t at = 0, int fade = 480) { if (p.v) p.v->stop(fade, at); if (p.child) { stop(p.child, true); p.child->freed = true; p.child = nullptr; } }
Instance::~Instance() { for (auto *l : {&plays, &ahead}) for (auto &p : *l) silence(*p); }
static const Instrument *instrument(const Guid &g) { auto it = W.instruments.find(g); return it == W.instruments.end() ? nullptr : it->second; }
static int choose(Instance *i, const Instrument &m, int inOrder) {
    int n = (int)m.list.size(); if (n < 2) return 0; auto &t = i->turn[&m]; if (inOrder >= 0) return inOrder % n;
    if (m.play == 1 || m.play == 2 || m.play > 4) { float all = 0; for (auto &x : m.list) all += std::max(0.f, x.second); for (int tries = 0;; tries++) { float r = dice() * all; int k = 0; for (; k < n - 1 && (r -= std::max(0.f, m.list[k].second)) >= 0;) k++; if (m.play == 2 && k + 1 == W.turns[&m] && tries < 8) continue; W.turns[&m] = k + 1; return k; } }
    if (m.play == 3) return W.turns[&m]++ % n; return t.first++ % n;
}
/// Goes down from an instrument to the one that sounds and gets that ready; `from`: how far into it the timeline already is.
static bool fill(Instance *i, Play &p, int64_t from, int inOrder) {
    p.chain.clear(); p.v = nullptr; p.leaf = nullptr; const Instrument *m = p.put; for (int k = 0; m && k < 8; k++) { p.chain.push_back(m); for (auto &q : W.modulators[m->id]) if (q->type == 1) i->chance.erase(q->id); if (m->list.empty()) break; m = instrument(m->list[choose(i, *m, k ? -1 : inOrder)].first); if (m && dice() * 100 >= m->chance) return false; }
    if (!m) return false; p.leaf = m; p.volume = p.pitch = 0; p.age = 0; for (auto *x : p.chain) { p.volume += x->volume; p.pitch += x->pitch; }
    if (m->kind == (int)id4("WAIB")) {
        auto w = W.waves.find(m->wave); if (w == W.waves.end() || w->second.first->bank < 0 || w->second.first->bank >= (int)w->second.second->parts.size()) return false; sound::File f = w->second.second->parts[w->second.first->bank]; f.sub = w->second.first->sub + 1; sound::Facts k; if (!sound::facts(f, k)) return false;
        bool loops = false; for (auto *x : p.chain) loops |= x->list.empty() && x->loops < 0; int64_t start = (int64_t)((from + (int64_t)m->trim) * (double)k.rate / sound::RATE); if (m->seekPart > 0 && !m->trim) start += (int64_t)(m->seekPart / 100 * k.frames); if (start >= k.frames) { if (!loops) return false; start %= std::max<int64_t>(1, k.frames); }
        p.v = sound::prepare(f, loops ? sound::Loop::WHOLE : sound::Loop::ONCE, start);
    } else if (m->kind == (int)id4("EVIB")) { auto e = W.events.find(m->event); if (e == W.events.end() || e->second->snapshot) return false; int depth = 0; for (Instance *x = i; x; x = x->parent) depth++; if (depth > 5) return false; p.child = create(e->second.get()); p.child->parent = i; p.child->at = (double)from; p.child->state = STARTING; for (auto &s : m->stubs) p.child->knobs[s.first] = {s.second, s.second}; }
    else if (m->kind == (int)id4("SLNB")) p.silence = (int64_t)(m->duration * sound::RATE);
    else if (m->kind == (int)id4("CMDB")) { auto e = W.events.find(m->event); if (e != W.events.end()) { if (m->command == 0) { auto *n = create(e->second.get()); n->state = STARTING; n->where = i->where; n->freed = true; } else for (auto *x : std::vector<Instance *>(e->second->living)) stop(x, m->command == 2); } else if (W.params.count(m->event)) W.global[m->event] = m->value; return false; }
    else return false;
    return true;
}
static std::unique_ptr<Play> make(Instance *i, const Instrument *m, const Box *b, int64_t from, bool locked) {
    if (!m || (m->chance < 100 && dice() * 100 >= m->chance) || !holds(i, m->when)) return nullptr; if (m->most > 0 && m->most < 1000) { int n = 0; for (auto &p : i->plays) n += p->put == m && !p->over; if (n >= m->most) return nullptr; }
    auto p = std::make_unique<Play>(); p->put = m; if (b) p->box = *b; p->locked = locked; p->loops = m->loops; for (auto &x : m->list) if (auto *y = instrument(x.first)) if (m->list.size() == 1) p->loops = p->loops ? p->loops : y->loops; if (!fill(i, *p, from, -1)) return nullptr; return p;
}
static void sounds(Play &p, int64_t when) { if (p.v) { p.v->begin = when; } }
static bool entered(Instance *i, const Box &b) { return std::any_of(i->plays.begin(), i->plays.end(), [&](auto &p) { return !p->over && !p->sheet && p->put && p->put->id == b.what && p->box.start == b.start; }); }
/// Everything that lies over one point of the timeline.
static void over(Instance *i, int64_t at, std::vector<std::unique_ptr<Play>> &to) { if (!i->d->line) return; for (auto &b : i->d->line->locked) if (b.start <= at && at < (int64_t)b.start + b.length) if (auto p = make(i, instrument(b.what), &b, at - b.start, true)) to.push_back(std::move(p)); }
static bool open(Instance *i, const Transition &t) { if (!holds(i, t.when)) return false; for (auto &r : t.ranges) if (!within(i, r.param, r.low, r.high)) return false; return true; }
static const Marker *goal(Instance *i, const Transition &t) { for (auto &m : i->d->line->markers) if (m.id == t.to) return &m; return nullptr; }
static double beat(Instance *i, double at, const Transition &t) {   // the next bar or beat, if the jump waits for one
    if (t.unit != 1 && t.unit != 2) return at; auto &l = i->d->line->tempo; const Tempo *m = nullptr; for (auto &x : l) if (x.at <= at) m = &x; if (!m || m->bpm <= 0 || m->lower <= 0) return at; double one = sound::RATE * 60. / m->bpm * 4 / m->lower * (t.unit == 1 ? m->upper : .5) * std::max(1, t.quantity); return m->at + ceil((at - m->at) / one - 1e-6) * one;
}
static void start(Instance *i) {
    i->state = STARTING; i->waited = 0; i->inside.clear(); i->off = -1; i->age = 0; i->chance.clear(); if (i->d->snapshot) return; for (auto &p : i->plays) silence(*p); i->plays.clear(); i->ahead.clear(); i->aheadOf = -1; over(i, (int64_t)i->at, i->plays);
    if (i->d->line) for (auto &b : i->d->line->free) if (b.start == (uint32_t)i->at) if (auto p = make(i, instrument(b.what), &b, 0, false)) i->plays.push_back(std::move(p));
    for (auto &g : i->d->e->direct) { auto *m = instrument(g); if (!m) continue; auto p = std::make_unique<Play>(); p->put = m; p->sheet = true; p->loops = 0; p->sequence = m->list.size() > 0 && m->play == 0; if (p->sequence) { if (auto *f = instrument(m->list[0].first)) p->loops = f->loops; } else p->loops = m->loops; if (fill(i, *p, 0, p->sequence ? 0 : -1)) i->plays.push_back(std::move(p)); }
}
static void sheets(Instance *i) {   // instruments that wait for a parameter
    auto see = [&](const Guid &g, bool in) { auto *m = instrument(g); if (!m) return; in = in && holds(i, m->when); if (in == (i->inside.count(m) > 0)) return; if (in) { i->inside.insert(m); if (auto p = make(i, m, nullptr, 0, false)) { p->sheet = true; i->plays.push_back(std::move(p)); } } else { i->inside.erase(m); for (auto &p : i->plays) if (p->put == m && p->sheet && p->loops < 0) { p->released = p->age; float r = release(m->id); if (r <= 0) { silence(*p); p->over = true; } else if (p->v) p->v->stop((int)(r * sound::RATE / 1000)); } } };
    for (auto *l : i->d->sheets) { for (auto &g : l->instruments) see(g, true); for (auto &b : l->boxes) see(b.what, within(i, l->param, b.low, b.high)); }
}
static void end(Instance *i) { for (auto &p : i->plays) silence(*p); i->plays.clear(); i->ahead.clear(); i->aheadOf = -1; i->state = STOPPED; }
static void stop(Instance *i, bool now) {
    if (i->state == STOPPED) return; float r = release(i->d->e->id); for (auto &g : {i->d->e->master, i->d->e->input}) r = std::max(r, release(g)); for (auto &p : i->plays) for (auto *x : p->chain) r = std::max(r, release(x->id)); if (now || r <= 0 || i->state == STARTING) { end(i); return; }
    i->state = STOPPING; i->off = i->age; for (auto &p : i->plays) { p->released = p->age; float own = 0; for (auto *x : p->chain) own = std::max(own, release(x->id)); int f = (int)(std::max(own, r) * sound::RATE / 1000); if (p->v) p->v->stop(std::max(f, 480)); if (p->child) stop(p->child, false); }
}
static void loudness(Instance *i) {
    float gain = i->volume * i->above; sound::Heard h; Instance *root = i; while (root->parent) root = root->parent;
    if (i->d->space) {
        const Place *ear = &W.ears[0]; float best = 1e30f; for (int e = 0; e < W.earCount && e < (int)W.ears.size(); e++) { Vec v = root->where.at - W.ears[e].at; float q = dot(v, v); if (q < best) { best = q; ear = &W.ears[e]; } }
        static const int falls[] = {sound::SQUARED, sound::LINEAR, sound::INVERSE, sound::TAPERED, sound::LINEAR}; h = sound::hear(*ear, root->where.at, i->near >= 0 ? i->near : i->d->near, i->far >= 0 ? i->far : i->d->far, falls[std::clamp(i->d->curve, 0, 4)]); gain *= h.gain;
    }
    float tone = 0; gain *= sound::db(moved(i, i->d->e->id, 0, nullptr)); tone += moved(i, i->d->e->id, 1, nullptr) + i->abovePitch;
    for (auto &p : i->plays) {
        if (p->over) continue; float v = p->volume, t = p->pitch + tone, fade = 1; for (auto *x : p->chain) { v += moved(i, x->id, 0, p.get()); t += moved(i, x->id, 1, p.get()); fade *= moved(i, x->id, 4, p.get()); }
        Guid to = p->put->to; for (auto *x : p->chain) if (x->to) { to = x->to; break; } if (!to) to = i->d->e->master; float bus = 0, bt = 0; bus = reaches(i, to, 0, &bt); Guid m = i->d->e->master, in = i->d->e->input; { auto b = W.buses.find(m); if (b != W.buses.end() && !b->second->to && in && in != to) bus *= reaches(i, in, 0, &bt); }
        float g = gain * sound::db(v) * fade * bus; t += bt; if (p->child) { p->child->above = g; p->child->abovePitch = t; p->child->paused = false; p->child->where = root->where; }
        if (!p->v) continue; p->v->speed = std::clamp(powf(2, t / 12) * i->pitch, .01f, 16.f); sound::aim(*p->v, g, h);
    }
}
static void advance(Instance *i, int n) {
    int64_t clock = sound::clock(); double speed = i->pitch * powf(2, i->abovePitch / 12); int used = 0; const Timeline *l = i->d->line; bool justJumped = false;
    if (l) for (int turns = 0; used < n && turns < 16; turns++) {
        double left = (n - used) * speed, to = i->at + left; const Transition *jump = nullptr; double when = 0;
        if (i->state != STOPPING) for (auto *t : i->d->jumps) { double a; if (t->start == t->end) a = t->start; else { a = std::max(i->at, (double)t->start); if (a < t->end) a = beat(i, a, *t); if (a > t->end) continue; } if (a < i->at || (a == i->at && justJumped) || a > to) continue; if ((jump && a >= when) || !open(i, *t) || !goal(i, *t)) continue; if (t->chance < 100 && dice() * 100 >= t->chance) continue; jump = t; when = a; }
        double hold = 1e18; if (i->state != STOPPING) for (auto &s : l->sustain) if (s.first >= i->at && s.first < to && (!jump || s.first <= when) && (s.second.empty() || !holds(i, s.second) || true)) { if (s.first == i->at && i->state == SUSTAINING && i->keys > 0) { i->keys--; i->state = PLAYING; continue; } if (i->state == PLAYING && i->keys > 0) { i->keys--; continue; } hold = std::min(hold, (double)s.first); }
        double limit = std::min(jump ? when : to, hold); auto offset = [&](double x) { return clock + used + (int64_t)((x - i->at) / speed); };
        for (auto *list : {&l->locked, &l->free}) for (auto &b : *list) if (b.start > i->at && b.start <= limit && !entered(i, b)) if (auto p = make(i, instrument(b.what), &b, 0, list == &l->locked)) { sounds(*p, offset(b.start)); if (p->v) sound::play(p->v); i->plays.push_back(std::move(p)); }
        for (auto &p : i->plays) if (p->locked && !p->over) { double e = (double)p->box.start + p->box.length; if (e <= limit && e > i->at) { if (p->v && !p->v->ending) p->v->stop(48, offset(e)); if (p->child) stop(p->child, false); p->over = true; } }
        if (hold <= limit && hold < 1e17) { i->at = hold; i->state = SUSTAINING; break; } if (i->state == SUSTAINING) i->state = PLAYING;
        if (!jump) { i->at = to; break; }
        int64_t dest = goal(i, *jump)->at, t = offset(when); for (auto &p : i->plays) if (p->locked && !p->over) { if (p->v) p->v->stop(48, t); if (p->child) { stop(p->child, true); } p->over = true; }
        if (i->aheadOf != dest) { i->ahead.clear(); over(i, dest, i->ahead); } for (auto &p : i->ahead) { sounds(*p, t); if (p->v) sound::play(p->v); i->plays.push_back(std::move(p)); } i->ahead.clear(); i->aheadOf = -1;
        for (auto &b : l->free) if (b.start == dest) if (auto p = make(i, instrument(b.what), &b, 0, false)) { sounds(*p, t); if (p->v) sound::play(p->v); i->plays.push_back(std::move(p)); }
        used += (int)((when - i->at) / speed); i->at = (double)dest; justJumped = true;
    }
    if (l && i->state == PLAYING && i->aheadOf < 0) for (auto *t : i->d->jumps) if (t->start == t->end && t->start > i->at && t->start - i->at < sound::RATE * speed && open(i, *t)) if (auto *m = goal(i, *t)) { i->aheadOf = m->at; over(i, m->at, i->ahead); break; }   // the way back is loaded a second before it is needed
}
static void tick(Instance *i, int n) {
    if (i->state == STOPPED) return; bool halt = halted(i); for (auto &p : i->plays) { if (p->v) p->v->paused = halt; if (p->child && halt) p->child->paused = true; } if (halt) return;
    for (auto &[g, k] : i->knobs) if (k.now != k.want) { auto it = W.params.find(g); float up = it == W.params.end() ? 0 : it->second->up, down = it == W.params.end() ? 0 : it->second->down > 0 ? it->second->down : up; float s = (k.want > k.now ? up : down) * n / sound::RATE; if (s <= 0) k.now = k.want; else k.now = k.want > k.now ? std::min(k.want, k.now + s) : std::max(k.want, k.now - s); }
    if (i->d->snapshot) { i->state = i->state == STOPPING ? STOPPED : PLAYING; return; }
    if (i->state == STARTING) {   // waits for all of its sounds, so that they begin together
        if (!i->waited) sheets(i); bool all = true; for (auto &p : i->plays) if (p->v && !p->v->ready()) all = false; i->waited += n; if (!all && i->waited < sound::RATE) return;
        i->state = PLAYING; loudness(i); int64_t now = sound::clock(); for (auto &p : i->plays) if (p->v) { sounds(*p, now); sound::play(p->v); }
    }
    advance(i, n); i->age += n; if (i->state != STOPPING) { size_t had = i->plays.size(); sheets(i); for (size_t k = had; k < i->plays.size(); k++) if (i->plays[k]->v) { sounds(*i->plays[k], sound::clock()); sound::play(i->plays[k]->v); } }
    for (size_t k = 0; k < i->plays.size(); k++) { auto &p = i->plays[k]; if (p->over) continue; p->age += n; bool done = p->v ? p->v->done() : p->child ? p->child->state == STOPPED : p->age >= p->silence; if (!done) continue;
        if (p->child) { p->child->freed = true; p->child = nullptr; } if (p->released >= 0 || i->state == STOPPING) { p->over = true; continue; }
        bool again = false; if (p->sequence && p->loops == 0) { p->next++; again = p->next < (int)p->put->list.size(); if (again) if (auto *f = instrument(p->put->list[p->next].first)) p->loops = f->loops; } else if (p->loops != 0 && !(p->put->list.empty() && p->leaf && p->leaf->kind == (int)id4("WAIB") && p->loops < 0)) { if (p->loops > 0) p->loops--; again = true; }
        if (again && fill(i, *p, 0, p->sequence ? p->next : -1)) { if (p->v) { sounds(*p, sound::clock()); sound::play(p->v); } } else p->over = true; }
    i->plays.erase(std::remove_if(i->plays.begin(), i->plays.end(), [](auto &p) { return p->over; }), i->plays.end()); loudness(i);
    if (i->state == SUSTAINING) return; bool more = i->d->line && i->state != STOPPING && i->at < i->d->length; if (!more && i->state != STOPPING && i->d->line) for (auto *t : i->d->jumps) if (t->start >= i->at && open(i, *t)) more = true; if (i->plays.empty() && !more) end(i);
}
static void tidy() { for (size_t k = 0; k < W.instances.size();) { auto &i = W.instances[k]; if (i->dead || (i->freed && i->state == STOPPED)) { auto &l = i->d->living; l.erase(std::remove(l.begin(), l.end(), i.get()), l.end()); W.living.erase(i.get()); for (auto &x : W.instances) if (x->parent == i.get()) { x->parent = nullptr; x->freed = true; end(x.get()); } auto gone = std::move(i); W.instances.erase(W.instances.begin() + k); } else k++; } }
static void everything(int n) { for (size_t k = 0; k < W.instances.size(); k++) tick(W.instances[k].get(), n); tidy(); }
static Instance *create(Description *d) { auto i = std::make_unique<Instance>(); i->d = d; auto *p = i.get(); W.living.insert(p); d->living.push_back(p); W.instances.push_back(std::move(i)); return p; }

static int add(std::unique_ptr<Loaded> l, void **out) {
    std::vector<uint8_t> head; const uint8_t *p; size_t n; if (l->file.memory) { p = l->file.memory->data(); n = l->file.memory->size(); } else { if (!sound::load(l->file.path, head)) return FILE_NOTFOUND; p = head.data(); n = head.size(); l->file.size = (int64_t)n; }
    if (!l->bank.read(p, n)) return FORMAT; for (auto &b : W.banks) if (b->bank.id == l->bank.id) { if (out) *out = b.get(); return ALREADY_LOADED; }
    for (auto &[at, size] : l->bank.sounds) { sound::File f = l->file; f.at = at; f.size = size; f.kind = ".fsb"; if (at + 4 <= n && memcmp(p + at, "FSB5", 4)) LOG("fmod: the sounds of %s are locked", l->path.c_str()); l->parts.push_back(f); }
    LOG("fmod: %s, format %x, %zu events, %zu sounds", l->path.c_str(), l->bank.version, l->bank.events.size(), l->bank.waves.size()); auto *r = l.get(); W.living.insert(r); W.banks.push_back(std::move(l)); link(); if (out) *out = r; return OK;
}
static int text(const std::string &s, char *to, int size, int *got) { if (got) *got = (int)s.size() + 1; if (to && size > 0) { int n = std::min((int)s.size(), size - 1); memcpy(to, s.data(), n); to[n] = 0; if (n < (int)s.size()) return 65; } return OK; }
struct About { const char *name; uint32_t id[2]; float low, high, first; int type; uint32_t flags; Guid guid; };
static void about(const Param &p, About *o) { o->name = p.name.c_str(); o->id[0] = p.id.a; o->id[1] = p.id.b; o->low = p.low; o->high = p.high; o->first = p.first; o->type = (int)p.type; o->flags = (p.type ? 2 : 0) | (p.labels.empty() ? 0 : 0x18); if (W.version >= 0x00020200) o->guid = p.id; }
static const Param *byName(const std::vector<const Param *> *l, const char *n) { if (!n) return nullptr; const char *s = strrchr(n, '/'); std::string k = s && !strncasecmp(n, "parameter:", 10) ? s + 1 : n; if (l) { for (auto *p : *l) if (!strcasecmp(p->name.c_str(), k.c_str())) return p; return nullptr; } for (auto &[g, p] : W.params) if (!strcasecmp(p->name.c_str(), k.c_str())) return p; return nullptr; }
static const Param *byId(uint64_t id) { for (auto &[g, p] : W.params) if (g.a == (uint32_t)id && g.b == (uint32_t)(id >> 32)) return p; return nullptr; }
static bool number(const Param &p, const char *label, float &v) { for (size_t i = 0; i < p.labels.size(); i++) if (label && !strcasecmp(p.labels[i].c_str(), label)) { v = (float)i; return true; } return false; }
static int turn(Instance *i, const Param *p, float v, bool atOnce) { if (!p) return EVENT_NOTFOUND; v = std::clamp(v, p->low, p->high); if (!i) { W.global[p->id] = v; return OK; } auto [k, fresh] = i->knobs.try_emplace(p->id, Knob{v, v}); if (!fresh) { k->second.want = v; if (atOnce || i->state == STOPPED) k->second.now = v; } return OK; }
static std::vector<const Bus *> mixers(Loaded *l) { std::vector<const Bus *> r; for (auto &[g, b] : l->bank.buses) if (W.names.count(g)) r.push_back(&b); return r; }
}

#define HAVE(T, x, p) Lock g_(sound::lock); auto *x = living<T>(p); if (!x) return INVALID_HANDLE
#define BUS(x, p) Lock g_(sound::lock); auto *x = (BusState *)p; if (!x || !(W.states.count(x->id) && &W.states[x->id] == x)) return INVALID_HANDLE
#define VCAS(x, p) Lock g_(sound::lock); auto *x = (BusState *)p; if (!x || !(W.vcaStates.count(x->id) && &W.vcaStates[x->id] == x)) return INVALID_HANDLE

// ---- the system ----------------------------------------------------------------------------------------------------------------
FN int FMOD_Studio_System_Create(void **out, uint32_t version) { Lock g(sound::lock); W.version = version; static bool once = (sound::every(everything), true); (void)once; if (out) *out = &systemHandle; return OK; }
FN int FMOD_Studio_System_Initialize(void *, int, uint32_t, uint32_t, void *) { W.on = true; sound::open(); return OK; }
FN bool FMOD_Studio_System_IsValid(void *s) { return s == &systemHandle; }
FN int FMOD_Studio_System_GetCoreSystem(void *, void **o) { *o = &coreHandle; return OK; }
FN int FMOD_Studio_System_GetLowLevelSystem(void *, void **o) { *o = &coreHandle; return OK; }
FN int FMOD_Studio_System_Update(void *) { return OK; }
FN int FMOD_Studio_System_UnloadAll(void *) { Lock g(sound::lock); W.instances.clear(); for (auto &[k, d] : W.events) W.living.erase(d.get()); W.events.clear(); for (auto &b : W.banks) W.living.erase(b.get()); W.banks.clear(); W.living.clear(); link(); return OK; }
FN int FMOD_Studio_System_Release(void *s) { W.on = false; return FMOD_Studio_System_UnloadAll(s); }
FN int FMOD_Studio_System_LoadBankFile(void *, const char *path, uint32_t, void **out) { Lock g(sound::lock); if (out) *out = nullptr; std::string p = sound::found(path ? path : ""); if (p.empty()) { LOG("fmod: no bank %s", path ? path : "?"); return FILE_NOTFOUND; } auto l = std::make_unique<Loaded>(); l->path = p; l->file.path = p; return add(std::move(l), out); }
FN int FMOD_Studio_System_LoadBankMemory(void *, const uint8_t *data, int size, int, uint32_t, void **out) { Lock g(sound::lock); if (out) *out = nullptr; if (!data || size <= 0) return INVALID_PARAM; auto l = std::make_unique<Loaded>(); l->path = "a bank from memory"; l->file.memory = std::make_shared<std::vector<uint8_t>>(data, data + size); l->file.size = size; return add(std::move(l), out); }
FN int FMOD_Studio_System_LookupID(void *, const char *path, Guid *out) { Lock g(sound::lock); auto it = W.ids.find(lower(path)); if (it == W.ids.end()) return EVENT_NOTFOUND; *out = it->second; return OK; }
FN int FMOD_Studio_System_LookupPath(void *, const Guid *id, char *to, int size, int *got) { Lock g(sound::lock); auto it = W.names.find(*id); if (it == W.names.end()) return EVENT_NOTFOUND; return text(it->second, to, size, got); }
static bool parse(const char *s, Guid &out) { if (!s) return false; uint8_t b[16]; int n = 0; for (; *s && n < 32; s++) { int v = *s >= '0' && *s <= '9' ? *s - '0' : (*s | 32) >= 'a' && (*s | 32) <= 'f' ? (*s | 32) - 'a' + 10 : -1; if (v < 0) continue; if (n & 1) b[n / 2] |= v; else b[n / 2] = v << 4; n++; } if (n < 32) return false; std::swap(b[0], b[3]); std::swap(b[1], b[2]); std::swap(b[4], b[5]); std::swap(b[6], b[7]); memcpy(&out, b, 16); return true; }
FN int FMOD_Studio_ParseID(const char *s, Guid *out) { return parse(s, *out) ? OK : INVALID_PARAM; }
static int event(const Guid &g, void **out) { auto it = W.events.find(g); if (it == W.events.end()) { *out = nullptr; return EVENT_NOTFOUND; } *out = it->second.get(); return OK; }
FN int FMOD_Studio_System_GetEvent(void *, const char *path, void **out) { Lock g(sound::lock); Guid id; *out = nullptr; if (path && *path == '{') { if (!parse(path, id)) return INVALID_PARAM; } else { auto it = W.ids.find(lower(path)); if (it == W.ids.end()) return EVENT_NOTFOUND; id = it->second; } return event(id, out); }
FN int FMOD_Studio_System_GetEventByID(void *, const Guid *id, void **out) { Lock g(sound::lock); return event(*id, out); }
static int bus(const Guid &g, void **out) { auto it = W.states.find(g); *out = nullptr; if (it == W.states.end() || !W.buses.count(g)) return EVENT_NOTFOUND; *out = &it->second; return OK; }
FN int FMOD_Studio_System_GetBusByID(void *, const Guid *id, void **out) { Lock g(sound::lock); return bus(*id, out); }
FN int FMOD_Studio_System_GetBus(void *, const char *path, void **out) { Lock g(sound::lock); *out = nullptr; auto it = W.ids.find(lower(path)); if (it == W.ids.end()) return EVENT_NOTFOUND; return bus(it->second, out); }
static int vca(const Guid &g, void **out) { auto it = W.vcaStates.find(g); *out = nullptr; if (it == W.vcaStates.end() || !W.vcas.count(g)) return EVENT_NOTFOUND; *out = &it->second; return OK; }
FN int FMOD_Studio_System_GetVCAByID(void *, const Guid *id, void **out) { Lock g(sound::lock); return vca(*id, out); }
FN int FMOD_Studio_System_GetVCA(void *, const char *path, void **out) { Lock g(sound::lock); *out = nullptr; auto it = W.ids.find(lower(path)); if (it == W.ids.end()) return EVENT_NOTFOUND; return vca(it->second, out); }
FN int FMOD_Studio_System_GetBankByID(void *, const Guid *id, void **out) { Lock g(sound::lock); *out = nullptr; for (auto &b : W.banks) if (b->bank.id == *id) { *out = b.get(); return OK; } return EVENT_NOTFOUND; }
FN int FMOD_Studio_System_GetBank(void *s, const char *path, void **out) { Lock g(sound::lock); *out = nullptr; auto it = W.ids.find(lower(path)); return it == W.ids.end() ? EVENT_NOTFOUND : FMOD_Studio_System_GetBankByID(s, &it->second, out); }
FN int FMOD_Studio_System_GetBankCount(void *, int *n) { Lock g(sound::lock); *n = (int)W.banks.size(); return OK; }
FN int FMOD_Studio_System_GetBankList(void *, void **l, int size, int *n) { Lock g(sound::lock); int k = 0; for (auto &b : W.banks) if (k < size) l[k++] = b.get(); *n = k; return OK; }
FN int FMOD_Studio_System_SetNumListeners(void *, int n) { Lock g(sound::lock); W.earCount = std::clamp(n, 1, 8); W.ears.resize(std::max((size_t)W.earCount, W.ears.size())); return OK; }
FN int FMOD_Studio_System_GetNumListeners(void *, int *n) { *n = W.earCount; return OK; }
FN int FMOD_Studio_System_SetListenerAttributes(void *, int n, const Place *p, const Vec *) { Lock g(sound::lock); if (n < 0 || n > 7 || !p) return INVALID_PARAM; if (n >= (int)W.ears.size()) W.ears.resize(n + 1); W.ears[n] = *p; return OK; }
FN int FMOD_Studio_System_GetListenerAttributes(void *, int n, Place *p, Vec *) { Lock g(sound::lock); if (n < 0 || n >= (int)W.ears.size()) return INVALID_PARAM; *p = W.ears[n]; return OK; }
FN int FMOD_Studio_System_GetParameterDescriptionByName(void *, const char *n, About *o) { Lock g(sound::lock); auto *p = byName(nullptr, n); if (!p) return EVENT_NOTFOUND; about(*p, o); return OK; }
FN int FMOD_Studio_System_GetParameterDescriptionByID(void *, uint64_t id, About *o) { Lock g(sound::lock); auto *p = byId(id); if (!p) return EVENT_NOTFOUND; about(*p, o); return OK; }
FN int FMOD_Studio_System_SetParameterByName(void *, const char *n, float v, bool now) { Lock g(sound::lock); return turn(nullptr, byName(nullptr, n), v, now); }
FN int FMOD_Studio_System_SetParameterByID(void *, uint64_t id, float v, bool now) { Lock g(sound::lock); return turn(nullptr, byId(id), v, now); }
FN int FMOD_Studio_System_SetParameterByNameWithLabel(void *, const char *n, const char *l, bool now) { Lock g(sound::lock); auto *p = byName(nullptr, n); float v; return p && number(*p, l, v) ? turn(nullptr, p, v, now) : EVENT_NOTFOUND; }
FN int FMOD_Studio_System_SetParameterByIDWithLabel(void *, uint64_t id, const char *l, bool now) { Lock g(sound::lock); auto *p = byId(id); float v; return p && number(*p, l, v) ? turn(nullptr, p, v, now) : EVENT_NOTFOUND; }
static int tell(const Param *p, float *a, float *b) { if (!p) return EVENT_NOTFOUND; float v = value(nullptr, p->id); if (a) *a = v; if (b) *b = v; return OK; }
FN int FMOD_Studio_System_GetParameterByName(void *, const char *n, float *a, float *b) { Lock g(sound::lock); return tell(byName(nullptr, n), a, b); }
FN int FMOD_Studio_System_GetParameterByID(void *, uint64_t id, float *a, float *b) { Lock g(sound::lock); return tell(byId(id), a, b); }

// ---- banks ------------------------------------------------------------------------------------------------------------------------
FN bool FMOD_Studio_Bank_IsValid(void *b) { Lock g(sound::lock); return living<Loaded>(b); }
FN int FMOD_Studio_Bank_Unload(void *h) {
    HAVE(Loaded, b, h); for (auto &[g, e] : b->bank.events) { auto d = W.events.find(g); if (d == W.events.end() || d->second->in != b) continue; for (auto *i : d->second->living) i->dead = true; }
    for (auto &i : W.instances) if (i->dead) end(i.get()); tidy(); for (auto &[g, e] : b->bank.events) { auto d = W.events.find(g); if (d != W.events.end() && d->second->in == b) { W.living.erase(d->second.get()); W.events.erase(d); } }
    for (auto &i : W.instances) { for (auto &p : i->plays) silence(*p); i->plays.clear(); i->ahead.clear(); i->aheadOf = -1; } W.turns.clear(); W.living.erase(b); W.banks.erase(std::find_if(W.banks.begin(), W.banks.end(), [&](auto &x) { return x.get() == b; })); link(); return OK;
}
FN int FMOD_Studio_Bank_GetID(void *h, Guid *o) { HAVE(Loaded, b, h); *o = b->bank.id; return OK; }
FN int FMOD_Studio_Bank_GetPath(void *h, char *t, int n, int *got) { HAVE(Loaded, b, h); return text(W.names.count(b->bank.id) ? W.names[b->bank.id] : "", t, n, got); }
FN int FMOD_Studio_Bank_GetLoadingState(void *h, int *s) { Lock g(sound::lock); *s = living<Loaded>(h) ? 3 : 1; return living<Loaded>(h) ? OK : INVALID_HANDLE; }
FN int FMOD_Studio_Bank_GetSampleLoadingState(void *h, int *s) { return FMOD_Studio_Bank_GetLoadingState(h, s); }
FN int FMOD_Studio_Bank_GetEventCount(void *h, int *n) { HAVE(Loaded, b, h); *n = (int)b->bank.events.size(); return OK; }
FN int FMOD_Studio_Bank_GetEventList(void *h, void **l, int size, int *n) { HAVE(Loaded, b, h); int k = 0; for (auto &[g, e] : b->bank.events) if (k < size) l[k++] = W.events[g].get(); if (n) *n = k; return OK; }
FN int FMOD_Studio_Bank_GetBusCount(void *h, int *n) { HAVE(Loaded, b, h); *n = (int)mixers(b).size(); return OK; }
FN int FMOD_Studio_Bank_GetBusList(void *h, void **l, int size, int *n) { HAVE(Loaded, b, h); int k = 0; for (auto *x : mixers(b)) if (k < size) l[k++] = &W.states[x->id]; if (n) *n = k; return OK; }
FN int FMOD_Studio_Bank_GetVCACount(void *h, int *n) { HAVE(Loaded, b, h); *n = (int)b->bank.vcas.size(); return OK; }
FN int FMOD_Studio_Bank_GetVCAList(void *h, void **l, int size, int *n) { HAVE(Loaded, b, h); int k = 0; for (auto &[g, x] : b->bank.vcas) if (k < size) l[k++] = &W.vcaStates[g]; if (n) *n = k; return OK; }
FN int FMOD_Studio_Bank_GetStringCount(void *h, int *n) { HAVE(Loaded, b, h); *n = (int)b->bank.names.ids.size(); return OK; }
FN int FMOD_Studio_Bank_GetStringInfo(void *h, int i, Guid *id, char *t, int n, int *got) { HAVE(Loaded, b, h); if (i < 0 || i >= (int)b->bank.names.ids.size()) return INVALID_PARAM; *id = b->bank.names.ids[i]; return text(name(b->bank.names, i), t, n, got); }

// ---- events ------------------------------------------------------------------------------------------------------------------------
FN bool FMOD_Studio_EventDescription_IsValid(void *d) { Lock g(sound::lock); return living<Description>(d); }
FN int FMOD_Studio_EventDescription_GetID(void *h, Guid *o) { HAVE(Description, d, h); *o = d->e->id; return OK; }
FN int FMOD_Studio_EventDescription_GetPath(void *h, char *t, int n, int *got) { HAVE(Description, d, h); return text(d->path, t, n, got); }
FN int FMOD_Studio_EventDescription_CreateInstance(void *h, void **out) { *out = nullptr; HAVE(Description, d, h); *out = create(d); return OK; }
FN int FMOD_Studio_EventDescription_Is3D(void *h, bool *o) { *o = false; HAVE(Description, d, h); *o = d->space; return OK; }
FN int FMOD_Studio_EventDescription_IsOneshot(void *h, bool *o) { *o = false; HAVE(Description, d, h); *o = d->once && !d->snapshot; return OK; }
FN int FMOD_Studio_EventDescription_IsStream(void *h, bool *o) { *o = false; HAVE(Description, d, h); *o = d->e->flags & 0x200; return OK; }
FN int FMOD_Studio_EventDescription_IsSnapshot(void *h, bool *o) { *o = false; HAVE(Description, d, h); *o = d->snapshot; return OK; }
FN int FMOD_Studio_EventDescription_IsDopplerEnabled(void *, bool *o) { *o = false; return OK; }
FN int FMOD_Studio_EventDescription_HasSustainPoint(void *h, bool *o) { *o = false; HAVE(Description, d, h); *o = d->line && !d->line->sustain.empty(); return OK; }
FN int FMOD_Studio_EventDescription_HasCue(void *h, bool *o) { return FMOD_Studio_EventDescription_HasSustainPoint(h, o); }
FN int FMOD_Studio_EventDescription_GetMinMaxDistance(void *h, float *a, float *b) { HAVE(Description, d, h); if (a) *a = d->near; if (b) *b = d->far; return OK; }
FN int FMOD_Studio_EventDescription_GetMinimumDistance(void *h, float *a) { return FMOD_Studio_EventDescription_GetMinMaxDistance(h, a, nullptr); }
FN int FMOD_Studio_EventDescription_GetMaximumDistance(void *h, float *b) { return FMOD_Studio_EventDescription_GetMinMaxDistance(h, nullptr, b); }
FN int FMOD_Studio_EventDescription_GetLength(void *h, int *o) { HAVE(Description, d, h); *o = (int)(d->length / (sound::RATE / 1000)); return OK; }
FN int FMOD_Studio_EventDescription_GetSampleLoadingState(void *h, int *s) { Lock g(sound::lock); *s = living<Description>(h) ? 3 : 1; return living<Description>(h) ? OK : INVALID_HANDLE; }
FN int FMOD_Studio_EventDescription_GetInstanceCount(void *h, int *n) { *n = 0; HAVE(Description, d, h); *n = (int)d->living.size(); return OK; }
FN int FMOD_Studio_EventDescription_GetInstanceList(void *h, void **l, int size, int *n) { HAVE(Description, d, h); int k = 0; for (auto *i : d->living) if (k < size) l[k++] = i; if (n) *n = k; return OK; }
FN int FMOD_Studio_EventDescription_ReleaseAllInstances(void *h) { HAVE(Description, d, h); for (auto *i : d->living) { end(i); i->freed = true; } return OK; }
FN int FMOD_Studio_EventDescription_GetParameterDescriptionCount(void *h, int *n) { *n = 0; HAVE(Description, d, h); *n = (int)d->params.size(); return OK; }
FN int FMOD_Studio_EventDescription_GetParameterCount(void *h, int *n) { return FMOD_Studio_EventDescription_GetParameterDescriptionCount(h, n); }
FN int FMOD_Studio_EventDescription_GetParameterDescriptionByIndex(void *h, int i, About *o) { HAVE(Description, d, h); if (i < 0 || i >= (int)d->params.size()) return INVALID_PARAM; about(*d->params[i], o); return OK; }
FN int FMOD_Studio_EventDescription_GetParameterDescriptionByName(void *h, const char *n, About *o) { HAVE(Description, d, h); auto *p = byName(&d->params, n); if (!p) return EVENT_NOTFOUND; about(*p, o); return OK; }
FN int FMOD_Studio_EventDescription_GetParameterDescriptionByID(void *h, uint64_t id, About *o) { HAVE(Description, d, h); auto *p = byId(id); if (!p) return EVENT_NOTFOUND; about(*p, o); return OK; }
FN int FMOD_Studio_EventDescription_GetUserPropertyCount(void *h, int *n) { *n = 0; HAVE(Description, d, h); *n = (int)(d->e->numbers.size() + d->e->texts.size()); return OK; }
FN int FMOD_Studio_EventDescription_SetUserData(void *h, void *p) { HAVE(Description, d, h); d->data = p; return OK; }
FN int FMOD_Studio_EventDescription_GetUserData(void *h, void **p) { *p = nullptr; HAVE(Description, d, h); *p = d->data; return OK; }

FN bool FMOD_Studio_EventInstance_IsValid(void *i) { Lock g(sound::lock); return living<Instance>(i); }
FN int FMOD_Studio_EventInstance_Start(void *h) { HAVE(Instance, i, h); auto &l = i->d->living; int most = i->d->e->most; if (most > 0 && most < 100000 && i->state == STOPPED) { int n = 0; Instance *old = nullptr; for (auto *x : l) if (x != i && x->state != STOPPED) { n++; if (!old || x->age > old->age) old = x; } if (n >= most && old) end(old); } if (i->state != STOPPED) i->at = 0; start(i); return OK; }
FN int FMOD_Studio_EventInstance_Stop(void *h, int mode) { HAVE(Instance, i, h); stop(i, mode == 1); i->at = 0; return OK; }
FN int FMOD_Studio_EventInstance_Release(void *h) { HAVE(Instance, i, h); i->freed = true; return OK; }
FN int FMOD_Studio_EventInstance_GetPlaybackState(void *h, int *s) { *s = STOPPED; HAVE(Instance, i, h); *s = i->state; return OK; }
FN int FMOD_Studio_EventInstance_GetDescription(void *h, void **o) { *o = nullptr; HAVE(Instance, i, h); *o = i->d; return OK; }
FN int FMOD_Studio_EventInstance_SetVolume(void *h, float v) { HAVE(Instance, i, h); i->volume = std::max(0.f, v); return OK; }
FN int FMOD_Studio_EventInstance_GetVolume(void *h, float *v, float *w) { HAVE(Instance, i, h); if (v) *v = i->volume; if (w) *w = i->volume; return OK; }
FN int FMOD_Studio_EventInstance_SetPitch(void *h, float v) { HAVE(Instance, i, h); i->pitch = std::clamp(v, .01f, 16.f); return OK; }
FN int FMOD_Studio_EventInstance_GetPitch(void *h, float *v, float *w) { HAVE(Instance, i, h); if (v) *v = i->pitch; if (w) *w = i->pitch; return OK; }
FN int FMOD_Studio_EventInstance_SetPaused(void *h, bool p) { HAVE(Instance, i, h); i->paused = p; return OK; }
FN int FMOD_Studio_EventInstance_GetPaused(void *h, bool *p) { *p = false; HAVE(Instance, i, h); *p = i->paused; return OK; }
FN int FMOD_Studio_EventInstance_KeyOff(void *h) { HAVE(Instance, i, h); i->keys++; return OK; }
FN int FMOD_Studio_EventInstance_TriggerCue(void *h) { return FMOD_Studio_EventInstance_KeyOff(h); }
FN int FMOD_Studio_EventInstance_GetTimelinePosition(void *h, int *o) { *o = 0; HAVE(Instance, i, h); *o = (int)(i->at / (sound::RATE / 1000)); return OK; }
FN int FMOD_Studio_EventInstance_SetTimelinePosition(void *h, int ms) { HAVE(Instance, i, h); i->at = std::max(0, ms) * (sound::RATE / 1000.); if (i->state == PLAYING || i->state == SUSTAINING) { for (auto &p : i->plays) if (p->locked) { silence(*p); p->over = true; } i->ahead.clear(); i->aheadOf = -1; std::vector<std::unique_ptr<Play>> l; over(i, (int64_t)i->at, l); for (auto &p : l) { sounds(*p, 0); if (p->v) sound::play(p->v); i->plays.push_back(std::move(p)); } } return OK; }
FN int FMOD_Studio_EventInstance_Set3DAttributes(void *h, const Place *p) { HAVE(Instance, i, h); if (!p) return INVALID_PARAM; i->where = *p; return OK; }
FN int FMOD_Studio_EventInstance_Get3DAttributes(void *h, Place *p) { HAVE(Instance, i, h); *p = i->where; return OK; }
FN int FMOD_Studio_EventInstance_SetProperty(void *h, int k, float v) { HAVE(Instance, i, h); if (k == 3) i->near = v; if (k == 4) i->far = v; return OK; }
FN int FMOD_Studio_EventInstance_GetProperty(void *h, int k, float *v) { HAVE(Instance, i, h); *v = k == 3 ? i->near : k == 4 ? i->far : -1; return OK; }
FN int FMOD_Studio_EventInstance_GetMinMaxDistance(void *h, float *a, float *b) { HAVE(Instance, i, h); if (a) *a = i->near >= 0 ? i->near : i->d->near; if (b) *b = i->far >= 0 ? i->far : i->d->far; return OK; }
FN int FMOD_Studio_EventInstance_IsVirtual(void *, bool *v) { *v = false; return OK; }
FN int FMOD_Studio_EventInstance_SetUserData(void *h, void *p) { HAVE(Instance, i, h); i->data = p; return OK; }
FN int FMOD_Studio_EventInstance_GetUserData(void *h, void **p) { *p = nullptr; HAVE(Instance, i, h); *p = i->data; return OK; }
static const Param *own(Instance *i, const char *n) { auto *p = byName(&i->d->params, n); return p ? p : byName(nullptr, n); }
FN int FMOD_Studio_EventInstance_SetParameterByName(void *h, const char *n, float v, bool now) { HAVE(Instance, i, h); return turn(i, own(i, n), v, now); }
FN int FMOD_Studio_EventInstance_SetParameterValue(void *h, const char *n, float v) { HAVE(Instance, i, h); return turn(i, own(i, n), v, false); }
FN int FMOD_Studio_EventInstance_SetParameterByID(void *h, uint64_t id, float v, bool now) { HAVE(Instance, i, h); return turn(i, byId(id), v, now); }
FN int FMOD_Studio_EventInstance_SetParametersByIDs(void *h, const uint64_t *ids, const float *v, int n, bool now) { HAVE(Instance, i, h); int r = OK; for (int k = 0; k < n; k++) r = std::max(r, turn(i, byId(ids[k]), v[k], now)); return r; }
FN int FMOD_Studio_EventInstance_SetParameterByNameWithLabel(void *h, const char *n, const char *l, bool now) { HAVE(Instance, i, h); auto *p = own(i, n); float v; return p && number(*p, l, v) ? turn(i, p, v, now) : EVENT_NOTFOUND; }
FN int FMOD_Studio_EventInstance_SetParameterByIDWithLabel(void *h, uint64_t id, const char *l, bool now) { HAVE(Instance, i, h); auto *p = byId(id); float v; return p && number(*p, l, v) ? turn(i, p, v, now) : EVENT_NOTFOUND; }
static int tell(Instance *i, const Param *p, float *a, float *b) { if (!p) return EVENT_NOTFOUND; auto k = i->knobs.find(p->id); float v = value(i, p->id); if (a) *a = k != i->knobs.end() ? k->second.want : v; if (b) *b = v; return OK; }
FN int FMOD_Studio_EventInstance_GetParameterByName(void *h, const char *n, float *a, float *b) { HAVE(Instance, i, h); return tell(i, own(i, n), a, b); }
FN int FMOD_Studio_EventInstance_GetParameterValue(void *h, const char *n, float *a, float *b) { return FMOD_Studio_EventInstance_GetParameterByName(h, n, a, b); }
FN int FMOD_Studio_EventInstance_GetParameterByID(void *h, uint64_t id, float *a, float *b) { HAVE(Instance, i, h); return tell(i, byId(id), a, b); }

// ---- buses and VCAs -------------------------------------------------------------------------------------------------------------------
FN bool FMOD_Studio_Bus_IsValid(void *p) { Lock g(sound::lock); for (auto &[k, s] : W.states) if (&s == p) return W.buses.count(k); return false; }
FN int FMOD_Studio_Bus_GetID(void *h, Guid *o) { BUS(b, h); *o = b->id; return OK; }
FN int FMOD_Studio_Bus_GetPath(void *h, char *t, int n, int *got) { BUS(b, h); return text(b->path, t, n, got); }
FN int FMOD_Studio_Bus_SetVolume(void *h, float v) { BUS(b, h); b->volume = std::max(0.f, v); return OK; }
FN int FMOD_Studio_Bus_GetVolume(void *h, float *v, float *w) { BUS(b, h); if (v) *v = b->volume; if (w) *w = b->volume; return OK; }
FN int FMOD_Studio_Bus_SetFaderLevel(void *h, float v) { return FMOD_Studio_Bus_SetVolume(h, v); }
FN int FMOD_Studio_Bus_SetMute(void *h, bool m) { BUS(b, h); b->mute = m; return OK; }
FN int FMOD_Studio_Bus_GetMute(void *h, bool *m) { BUS(b, h); *m = b->mute; return OK; }
FN int FMOD_Studio_Bus_SetPaused(void *h, bool m) { BUS(b, h); b->paused = m; return OK; }
FN int FMOD_Studio_Bus_GetPaused(void *h, bool *m) { BUS(b, h); *m = b->paused; return OK; }
FN int FMOD_Studio_Bus_StopAllEvents(void *h, int mode) { BUS(b, h); for (auto &i : W.instances) { if (i->parent) continue; Guid g = i->d->e->input; for (int k = 0; g && k < 20; k++) { if (g == b->id) { stop(i.get(), mode == 1); break; } auto x = W.buses.find(g); if (x == W.buses.end()) break; g = x->second->to; } } return OK; }
FN int FMOD_Studio_Bus_GetChannelGroup(void *h, void **o) { *o = h; return OK; }
FN bool FMOD_Studio_VCA_IsValid(void *p) { Lock g(sound::lock); for (auto &[k, s] : W.vcaStates) if (&s == p) return W.vcas.count(k); return false; }
FN int FMOD_Studio_VCA_GetID(void *h, Guid *o) { VCAS(b, h); *o = b->id; return OK; }
FN int FMOD_Studio_VCA_GetPath(void *h, char *t, int n, int *got) { VCAS(b, h); return text(b->path, t, n, got); }
FN int FMOD_Studio_VCA_SetVolume(void *h, float v) { VCAS(b, h); b->volume = std::max(0.f, v); return OK; }
FN int FMOD_Studio_VCA_GetVolume(void *h, float *v, float *w) { VCAS(b, h); if (v) *v = b->volume; if (w) *w = b->volume; return OK; }
FN int FMOD_Studio_VCA_SetFaderLevel(void *h, float v) { return FMOD_Studio_VCA_SetVolume(h, v); }

// ---- the little that is asked of the core ------------------------------------------------------------------------------------------------
FN int FMOD5_System_MixerSuspend(void *) { sound::pause(true); return OK; }
FN int FMOD5_System_MixerResume(void *) { sound::pause(false); return OK; }
FN int FMOD5_System_GetVersion(void *, uint32_t *v) { *v = W.version ? W.version : 0x00020200; return OK; }
FN int FMOD5_System_GetSoftwareFormat(void *, int *rate, int *mode, int *raw) { if (rate) *rate = sound::RATE; if (mode) *mode = 3; if (raw) *raw = 0; return OK; }
FN int FMOD5_System_GetDSPBufferSize(void *, uint32_t *size, int *n) { if (size) *size = sound::BLOCK; if (n) *n = 4; return OK; }
FN int FMOD5_System_GetMasterChannelGroup(void *, void **o) { *o = &coreHandle; return OK; }
FN int FMOD5_System_GetChannelsPlaying(void *, int *a, int *b) { if (a) *a = sound::voices(); if (b) *b = sound::voices(); return OK; }
FN int FMOD5_System_GetNumDrivers(void *, int *n) { *n = 1; return OK; }
FN int FMOD5_ChannelGroup_GetDSPClock(void *, uint64_t *a, uint64_t *b) { if (a) *a = (uint64_t)sound::clock(); if (b) *b = (uint64_t)sound::clock(); return OK; }
FN int FMOD5_ChannelGroup_GetNumDSPs(void *, int *n) { *n = 0; return OK; }
FN int FMOD5_ChannelGroup_GetDSP(void *, int, void **d) { *d = nullptr; return INVALID_PARAM; }
