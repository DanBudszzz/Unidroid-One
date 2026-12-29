// wwbank.cpp : reads Wwise sound banks, versions 88 (Wwise 2012) to 172 (Wwise 2025). The layout of each object was learned from wwiser (ISC licence).
#include "wwbank.h"
#include <algorithm>
#include <cmath>
namespace ww {
float ease(float t, float a, float b, uint32_t how) {
    t = std::clamp(t, 0.f, 1.f); constexpr float P = 3.14159265f; float k;
    switch (how) { case 0: k = 1 - (1 - t) * (1 - t) * (1 - t); break; case 1: k = sinf(t * P / 2); break; case 2: k = t * (3 - t) / 2; break; case 3: k = t > .5f ? 1 - sinf(P - P * t) / 2 : sinf(P * t) / 2; break; case 5: k = (1 - cosf(P * t)) / 2; break;
        case 6: k = t * (t + 1) / 2; break; case 7: k = 1 - cosf(t * P / 2); break; case 8: k = t * t * t; break; case 9: k = 0; break; default: k = t; }
    return a + (b - a) * k;
}
float Curve::operator()(float x) const {
    if (points.empty()) return 0; float y = points.back().y;
    for (size_t i = 0; i < points.size(); i++) { if (points[i].x >= x) { y = points[i].y; break; } if (i + 1 < points.size() && points[i + 1].x > x) { auto &a = points[i], &b = points[i + 1]; y = ease((x - a.x) / (b.x - a.x), a.y, b.y, a.how); break; } }
    if (scale == 2) return y <= -1 ? -96.3f : 20 * log10f(std::min(y, 1.f) + 1); return y;
}
namespace {
struct In {
    const uint8_t *p, *e; int v; bool bad = false;
    bool has(size_t n) { if ((size_t)(e - p) >= n) return true; bad = true; p = e; return false; }
    template <class T> T get() { T x{}; if (has(sizeof x)) { memcpy(&x, p, sizeof x); p += sizeof x; } return x; }
    int u8() { return get<uint8_t>(); } int u16() { return get<uint16_t>(); } uint32_t u32() { return get<uint32_t>(); } int s32() { return get<int32_t>(); } int s16() { return get<int16_t>(); } float f32() { return get<float>(); } double f64() { return get<double>(); }
    uint32_t var() { uint32_t c = u8(), x = c & 127; for (int i = 0; i < 5 && c & 128; i++) { c = u8(); x = x << 7 | (c & 127); } return x; }
    void skip(size_t n) { if (has(n)) p += n; }
    /// How many follow; never more than could still fit.
    uint32_t count(uint32_t n, size_t each) { if ((uint64_t)n * each > (size_t)(e - p)) { bad = true; p = e; return 0; } return n; }
};
Prop prop(int v, int id) {
    static const struct { int from; int8_t n[14]; } table[] = {   // VOLUME PITCH BUS_VOLUME GAIN OUT_VOLUME PAN_X PAN_Y DELAY TRANSITION CHANCE LOOP INITIAL_DELAY ATTENUATION SPEED
        {160, {0, 1, 4, 5, 0xd, 0x25, 0x26, 0x3a, 0x3b, 0x3c, 0x4a, 0x24, 0x4b, 0x23}}, {152, {0, 1, 4, 5, 0xd, 0x23, 0x24, 0x3a, 0x3b, 0x3c, 0x4a, 0x22, 0x4b, 0x21}}, {150, {0, 1, 4, 5, 0xd, 0x23, 0x24, 0x39, 0x3a, 0x3b, 0x54, 0x22, 0x55, 0x21}},
        {118, {0, 2, 5, 6, 0x18, 0xc, 0xd, 0xf, 0x10, 0x11, 0x3a, 0x3b, 0x46, 0x36}}, {112, {0, 2, 5, 0x21, 0x17, 0xb, 0xc, 0xe, 0xf, 0x10, 0x3a, 0x3b, -1, 0x36}}, {0, {0, 2, 4, 0x21, 0x17, 0xb, 0xc, 0xe, 0xf, 0x10, 7, 0x19, -1, -1}}};
    for (auto &t : table) if (v >= t.from) { for (int i = 0; i < 14; i++) if (t.n[i] == id) return (Prop)i; return OTHER; } return OTHER;
}
Prop param(int v, int id) {   // the same things, numbered differently where a curve or a state changes them
    static const struct { int from; int8_t n[14]; } table[] = {{160, {0, 1, 4, 5, 0xd, 0x25, 0x26, -1, -1, -1, -1, 0x24, -1, 0x23}}, {150, {0, 1, 4, 5, 0xd, 0x23, 0x24, -1, -1, -1, -1, 0x22, -1, 0x21}}, {118, {0, 2, 5, 7, 0x2b, 0x12, 0x13, -1, -1, -1, -1, 6, -1, 0xd}},
        {112, {0, 2, 5, 0x24, 0x3c, 0x14, 0x15, -1, -1, -1, -1, 6, -1, 0x29}}, {0, {0, 2, 4, 0x24, 0x16, 0x14, 0x15, -1, -1, -1, -1, 6, -1, -1}}};
    for (auto &t : table) if (v >= t.from) { for (int i = 0; i < 14; i++) if (t.n[i] == id) return (Prop)i; return OTHER; } return OTHER;
}
void points(In &in, Curve &c, uint32_t n) { n = in.count(n, 12); c.points.resize(n); for (auto &p : c.points) { p.x = in.f32(); p.y = in.f32(); p.how = in.u32(); } }
void values(In &in, std::vector<Value> &out) { int n = in.u8(); std::vector<uint8_t> id(n); for (auto &i : id) i = (uint8_t)in.u8(); for (auto i : id) { uint32_t raw = in.u32(); if (auto p = prop(in.v, i); p != OTHER) out.push_back({p, raw}); } }
void ranges(In &in, std::vector<Range> &out) { int n = in.u8(); std::vector<uint8_t> id(n); for (auto &i : id) i = (uint8_t)in.u8(); for (auto i : id) { uint32_t a = in.u32(), b = in.u32(); auto p = prop(in.v, i); if (p == OTHER) continue; bool w = p == DELAY || p == TRANSITION || p == LOOP; out.push_back({p, w ? number(a) : fraction(a), w ? number(b) : fraction(b)}); } }
void stateValues(In &in, std::vector<Value> &out) { int n = in.v <= 126 ? in.u8() : in.u16(); std::vector<int> id(n); for (auto &i : id) i = in.v <= 126 ? in.u8() : in.u16(); for (auto i : id) { uint32_t raw = in.u32(); if (auto p = param(in.v, i); p != OTHER) out.push_back({p, raw}); } }
void rtpcs(In &in, std::vector<Rtpc> &out) {
    int n = in.u16(); for (int i = 0; i < n && !in.bad; i++) { Rtpc r; r.id = in.u32(); if (in.v > 89) { r.type = in.u8(); in.u8(); } int what = in.v <= 89 ? (int)in.u32() : in.v <= 113 ? in.u8() : (int)in.var(); r.what = param(in.v, what); in.u32(); r.curve.scale = in.u8(); points(in, r.curve, in.u16()); if (r.what != OTHER) out.push_back(std::move(r)); }
}
void states(In &in, Node &n) {
    if (in.v <= 122) { uint32_t k = in.count(in.u32(), 7); for (uint32_t i = 0; i < k; i++) { States s; s.group = in.u32(); in.u8(); int m = in.u16(); for (int j = 0; j < m && !in.bad; j++) { uint32_t id = in.u32(); s.named[id] = in.u32(); } n.states.push_back(std::move(s)); } return; }
    uint32_t k = in.var(); for (uint32_t i = 0; i < k && !in.bad; i++) { in.var(); in.u8(); if (in.v > 126) in.u8(); }
    k = in.var(); for (uint32_t i = 0; i < k && !in.bad; i++) { States s; s.group = in.u32(); if (in.v > 154) in.u32(); in.u8(); uint32_t m = in.var(); for (uint32_t j = 0; j < m && !in.bad; j++) { uint32_t id = in.u32(); if (in.v <= 145) s.named[id] = in.u32(); else stateValues(in, s.own[id]); } n.states.push_back(std::move(s)); }
}
void place(In &in, Node &n) {
    int v = in.v, b = in.u8(), type = 0, three = 0; n.ownPlace = b & 1; if (!n.ownPlace) return;
    if (v <= 89) { int flat = in.u8(); n.inSpace = in.u8(); if (flat) in.u8(); } else n.inSpace = v <= 122 ? b >> 3 & 1 : v <= 129 ? b >> 4 & 1 : b >> 1 & 1;
    if (!n.inSpace) return; if (v <= 89) type = (int)in.u32(); else three = in.u8();
    if (v <= 129) n.falloff = in.u32(); bool path;
    if (v <= 89) { n.turning = in.u8() ? 1 : 0; path = (type & 3) != 1; if (!path) in.u8(); } else { n.turning = three & (v <= 126 ? 1 : 3); path = v <= 122 ? (three & 3) != 1 : v <= 126 ? (three >> 4 & 1) != 1 : v <= 129 ? (three >> 6 & 1) != 1 : (b >> 5 & 3) != 0; }
    n.falls = v <= 132 || three >> 3 & 1; n.ownPath = path; if (!path) return;
    if (v <= 89) { in.skip(4 + 1 + 4 + 1); } else in.skip(1 + 4);
    uint32_t k = in.count(in.u32(), 16); for (uint32_t i = 0; i < k; i++) { float x = in.f32(), y = in.f32(), z = in.f32(); in.u32(); if (!i) { n.vertex[0] = x; n.vertex[1] = y; n.vertex[2] = z; } }
    k = in.count(in.u32(), 8); in.skip(k * 8); in.skip((size_t)k * (v <= 89 ? 8 : 12));
}
void effects(In &in, int each) { int n = in.u8(); if (n) { in.u8(); in.skip((size_t)n * each); } }
void base(In &in, Node &n, bool feedback) {
    int v = in.v; in.u8(); effects(in, v <= 145 ? 7 : 6); if (v > 136) { in.u8(); int k = in.u8(); in.skip(k * 6); } if (v > 89 && v <= 145) in.u8();
    n.bus = in.u32(); n.parent = in.u32(); in.skip(v <= 89 ? 2 : 1); values(in, n.values); ranges(in, n.ranges); place(in, n); if (auto *a = n.value(ATTENUATION)) n.falloff = a->raw;
    bool aux; if (v <= 89) { in.skip(3); aux = in.u8(); } else aux = in.u8() >> 3 & 1; if (aux) in.skip(16); if (v >= 135) in.u32();
    if (v <= 89) { in.u8(); n.dropNew = in.u8(); in.u8(); n.most = in.u16(); n.everywhere = in.u8(); in.skip(3 + 4); } else { int b = in.u8(); n.dropNew = b & 1; n.everywhere = b >> 2 & 1; in.u8(); n.most = in.u16(); in.skip(2); }
    states(in, n); rtpcs(in, n.rtpcs); if (v <= 126 && feedback) in.u32();
}
void children(In &in, Node &n) { uint32_t k = in.count(in.u32(), 4); n.children.resize(k); for (auto &c : n.children) c = in.u32(); }
Media source(In &in) {
    Media m; int v = in.v; m.plugin = in.u32(); int s = v <= 89 ? (int)in.u32() : in.u8(); m.stream = v < 112 ? (s == 1 ? 2 : s == 2 ? 1 : 0) : s; m.id = in.u32();
    if (v <= 88) { in.u32(); if (s != 1) in.skip(8); } else if (v <= 89) { in.u32(); if (s != 1) in.u32(); in.u32(); } else if (v <= 112) { in.u32(); if (s != 2) in.u32(); in.u32(); } else if (v <= 150) in.u32(); else in.skip(8);
    m.local = in.u8() & 1; int type = m.plugin & 15; if (m.plugin != 0xFFFFFFFFu && m.plugin && (type == 2 || (type == 5 && v <= 126))) in.skip(in.u32()); return m;
}
void music(In &in, Node &n, Score &m, bool feedback) {
    if (in.v > 89) in.u8(); base(in, n, feedback); children(in, n); m.grid = in.f64(); m.gridOffset = in.f64(); m.tempo = in.f32(); m.beats = in.u8(); m.beatValue = in.u8(); m.ownMeter = in.u8();
    uint32_t k = in.count(in.u32(), 24); for (uint32_t i = 0; i < k; i++) { Stinger s; s.trigger = in.u32(); s.segment = in.u32(); s.sync = in.u32(); s.cue = in.u32(); in.skip(8); m.stingers.push_back(s); }
}
Fade fade(In &in) { Fade f; f.time = in.s32(); f.how = in.u32(); f.offset = in.s32(); return f; }
void rules(In &in, Score &m) {
    uint32_t n = in.count(in.u32(), 40); for (uint32_t i = 0; i < n && !in.bad; i++) {
        Rule r; uint32_t k = in.count(in.u32(), 4); while (k--) r.from.push_back(in.u32()); k = in.count(in.u32(), 4); while (k--) r.to.push_back(in.u32());
        r.out = fade(in); r.sync = in.u32(); r.cue = in.u32(); r.post = in.u8(); r.in = fade(in); r.entryCue = in.u32(); r.jump = in.u32(); if (in.v > 132) r.jumpType = in.u16(); r.entry = in.u16(); r.pre = in.u8(); in.u8();
        if (in.u8()) { r.segment = in.u32(); r.segmentIn = fade(in); r.segmentOut = fade(in); r.segmentPre = in.u8(); r.segmentPost = in.u8(); } m.rules.push_back(std::move(r));
    }
}
void items(In &in, std::vector<Item> &out, uint32_t n, int depth) {
    n = in.count(n, 22); for (uint32_t i = 0; i < n && !in.bad && depth < 40; i++) { Item t; t.segment = in.u32(); t.id = in.u32(); uint32_t k = in.u32(); t.type = in.s32(); t.loop = in.s16(); if (in.v > 89) { t.low = in.s16(); t.high = in.s16(); } t.weight = in.u32(); t.avoid = in.u16(); t.weighted = in.u8(); t.shuffle = in.u8(); items(in, t.items, k, depth + 1); out.push_back(std::move(t)); }
}
/// Which node is played for which switches and states: a tree with one level for each of them, written level by level.
Branch tree(const uint8_t *p, uint32_t size, uint32_t depth) {
    uint32_t n = size / 12; struct Walk { const uint8_t *p; uint32_t n, depth, left; Branch at(uint32_t i, uint32_t d) { Branch b; const uint8_t *q = p + (size_t)i * 12; memcpy(&b.key, q, 4); uint32_t x; memcpy(&x, q + 4, 4); uint32_t first = x & 0xFFFF, k = x >> 16;
        if (d == depth || first >= n || first + k > n || first <= i) b.node = x; else for (uint32_t c = 0; c < k && left; c++) { left--; b.next.push_back(at(first + c, d + 1)); } return b; } } w{p, n, depth, n * 2 + 8}; return n ? w.at(0, 0) : Branch();
}
void arguments(In &in, std::vector<Sync> &path) { uint32_t n = in.count(in.u32(), 5); path.resize(n); for (auto &a : path) a.group = in.u32(); for (auto &a : path) a.state = in.u8(); }
void except(In &in, Node &n) { uint32_t k = in.v <= 122 ? in.u32() : in.var(); k = in.count(k, 5); while (k--) { n.except.push_back(in.u32()); in.u8(); } }

/// One object of the bank. False if its bytes weren't used up exactly: then something was read wrongly.
bool object(In &in, Node &n, int kind, bool feedback) {
    int v = in.v; if (kind >= 0x10) { static const int now[] = {EFFECT, EFFECT, BUS, OTHER_KIND, OTHER_KIND, OTHER_KIND, OTHER_KIND, OTHER_KIND}, before[] = {OTHER_KIND, OTHER_KIND, EFFECT, EFFECT, BUS, OTHER_KIND, OTHER_KIND, OTHER_KIND}; kind = kind < 0x18 ? (v > 126 ? now : before)[kind - 0x10] : (int)OTHER_KIND; }
    n.kind = (Kind)kind; switch (kind) {
    case STATE: stateValues(in, n.values); break;
    case SOUND: n.media = source(in); base(in, n, feedback); break;
    case ACTION: {
        n.type = (uint32_t)in.u16(); n.target = in.u32(); n.onBus = in.u8() & 1; values(in, n.values); ranges(in, n.ranges); int what = n.type >> 8;
        auto active = [&] { n.how = in.u8() & 31; }; auto three = [&] { n.base = in.f32(); n.low = in.f32(); n.high = in.f32(); };
        switch (what) {
        case 4: case 5: active(); in.u32(); if (v >= 144) in.u32(); break;
        case 1: active(); if (v > 122) in.u8(); except(in, n); break;
        case 2: case 3: active(); n.relative = in.u8() & 1; except(in, n); break;
        case 0x12: case 0x19: n.group = in.u32(); n.state = in.u32(); break;
        case 0x13: case 0x14: active(); if (v > 89) in.u8(); n.meaning = in.u8(); three(); except(in, n); break;
        case 6: case 7: active(); except(in, n); break;
        case 8: case 9: case 0xA: case 0xB: case 0xC: case 0xD: case 0xE: case 0xF: case 0x20: case 0x30: active(); n.meaning = in.u8(); three(); except(in, n); break;
        case 0x1E: n.relative = in.u8(); three(); in.u8(); except(in, n); break;
        case 0x1C: case 0x1D: case 0x1F: case 0x21: case 0x10: case 0x11: case 0x22: case 0x23: case 0x40: break;
        default: in.p = in.e; } if (what == 0x1C || what == 0x22 || what == 0x1B) in.p = in.e; break; }
    case EVENT: { if (v > 154) in.skip(7); uint32_t k = in.count(v <= 122 ? in.u32() : in.var(), 4); while (k--) n.actions.push_back(in.u32()); break; }
    case RANDOM: {
        base(in, n, feedback); n.loop = in.u16(); n.loopLow = in.s16(); n.loopHigh = in.s16(); n.time = in.f32(); n.timeLow = in.f32(); n.timeHigh = in.f32(); n.avoid = in.u16(); n.transition = in.u8(); n.shuffle = in.u8(); n.sequence = in.u8();
        if (v <= 89) { n.weighted = in.u8(); n.restart = in.u8(); n.backwards = in.u8(); n.goesOn = in.u8(); n.shared = in.u8(); } else { int b = in.u8(); n.weighted = b & 1; n.restart = b & 2; n.backwards = b & 4; n.goesOn = b & 8; n.shared = b & 16; }
        children(in, n); int k = (int)in.count(in.u16(), 8); while (k--) { uint32_t id = in.u32(); n.list.push_back({id, in.s32()}); } break; }
    case SWITCH: {
        base(in, n, feedback); n.by.state = v <= 89 ? in.u32() == 1 : in.u8() == 1; n.by.group = in.u32(); n.other = in.u32(); n.goesOn = in.u8(); children(in, n); uint32_t k = in.count(in.u32(), 8);
        while (k-- && !in.bad) { uint32_t id = in.u32(), m = in.count(in.u32(), 4); auto &l = n.choices[id]; while (m--) l.push_back(in.u32()); }
        k = in.count(in.u32(), 13); while (k-- && !in.bad) { Choice c; c.node = in.u32(); if (v <= 89) { c.firstOnly = in.u8(); c.goesOn = in.u8(); c.stops = in.u32() == 1; } else { int b = in.u8(); c.firstOnly = b & 1; c.goesOn = b & 2; if (v <= 150) c.stops = (in.u8() & 7) == 1; } c.out = in.s32(); c.in = in.s32(); n.choice.push_back(c); } break; }
    case MIXER: base(in, n, feedback); children(in, n); break;
    case LAYERS: {
        base(in, n, feedback); children(in, n); uint32_t k = in.count(in.u32(), 14); while (k-- && !in.bad) { Layer l; l.id = in.u32(); rtpcs(in, l.rtpcs); l.by = in.u32(); if (v > 89) l.type = in.u8(); uint32_t m = in.count(in.u32(), 8); while (m-- && !in.bad) { uint32_t id = in.u32(); Curve c; points(in, c, in.u32()); l.parts.push_back({id, std::move(c)}); } n.layers.push_back(std::move(l)); }
        if (v > 118) n.goesOn = in.u8(); break; }
    case BUS: {
        n.parent = in.u32(); if (v > 126 && !n.parent) in.u32(); values(in, n.values);
        if (v > 122) { place(in, n); bool aux = in.u8() >> 3 & 1; if (aux) in.skip(16); if (v >= 135) in.u32(); }
        if (v <= 89) { in.skip(2); n.dropNew = in.u8(); in.u8(); n.most = in.u16(); in.skip(1 + 2 + 2 + 2); } else { if (v <= 122) in.u8(); n.dropNew = in.u8() & 1; n.most = in.u16(); in.skip(5); }
        n.recovery = in.s32(); in.f32(); uint32_t k = in.count(in.u32(), 18); while (k--) { Duck d; d.bus = in.u32(); d.volume = in.f32(); d.out = in.s32(); d.in = in.s32(); d.how = in.u8(); in.u8(); n.ducks.push_back(d); }
        effects(in, v <= 145 ? 7 : 6); if (v > 89 && v <= 145) in.skip(5 + 1); if (v > 136) { int m = in.u8(); in.skip(m * 6); } rtpcs(in, n.rtpcs); states(in, n); if (v <= 126 && feedback) in.u32(); break; }
    case SEGMENT: {
        n.music = std::make_unique<Score>(); auto &m = *n.music; music(in, n, m, feedback); m.length = in.f64(); uint32_t k = in.count(in.u32(), 12);
        while (k-- && !in.bad) { Cue c; c.id = in.u32(); c.at = in.f64(); if (v <= 136) { uint32_t s = in.count(in.u32(), 1); c.name.assign((const char *)in.p, s); in.skip(s); while (!c.name.empty() && !c.name.back()) c.name.pop_back(); } else while (int ch = in.u8()) c.name += (char)ch; m.cues.push_back(std::move(c)); } break; }
    case TRACK: {
        n.music = std::make_unique<Score>(); auto &m = *n.music; if (v > 89 && v <= 152) in.u8(); uint32_t k = in.count(in.u32(), 13); while (k-- && !in.bad) m.media.push_back(source(in)); if (v > 152) in.u8();
        k = in.count(in.u32(), 40); if (k) { while (k-- && !in.bad) { Clip c; c.track = in.u32(); c.media = in.u32(); if (v > 150) in.u32(); if (v > 132) c.event = in.u32(); c.at = in.f64(); c.trim = in.f64(); c.cut = in.f64(); c.length = in.f64(); m.clips.push_back(c); } m.tracks = (int)in.u32(); }
        k = in.count(in.u32(), 12); while (k-- && !in.bad) { Automation a; a.clip = in.u32(); a.type = (int)in.u32(); if (v < 112 && a.type > 1) a.type++; points(in, a.curve, in.u32()); m.automations.push_back(std::move(a)); }
        base(in, n, feedback); m.type = v <= 89 ? (int)in.u32() : in.u8(); if (v > 89 && m.type == 3) { m.by.state = in.u8() == 1; m.by.group = in.u32(); m.other = in.u32(); k = in.count(in.u32(), 4); while (k--) m.per.push_back(in.u32()); m.out = fade(in); in.skip(8); m.in = fade(in); }
        if (v <= 172) in.s32(); break; }
    case MUSIC_SWITCH: { n.music = std::make_unique<Score>(); auto &m = *n.music; music(in, n, m, feedback); rules(in, m); m.goesOn = in.u8(); arguments(in, m.path); uint32_t size = in.u32(); m.weighted = in.u8(); size = in.count(size, 1); m.tree = tree(in.p, size, (uint32_t)m.path.size()); in.skip(size); break; }
    case MUSIC_LIST: { n.music = std::make_unique<Score>(); auto &m = *n.music; music(in, n, m, feedback); rules(in, m); in.u32(); items(in, m.list, 1, 0); break; }
    case FALLOFF: {
        if (v > 136) in.u8(); n.cone = in.u8() & 1; if (n.cone) { n.inside = in.f32(); n.outside = in.f32(); n.coneVolume = in.f32(); in.f32(); if (v > 89) in.f32(); }
        n.curve = in.get<int8_t>(); in.skip(v <= 89 ? 4 : v <= 141 ? 6 : v <= 154 ? 18 : 23); int k = in.u8(); while (k-- && !in.bad) { Curve c; c.scale = in.u8(); points(in, c, in.u16()); n.curves.push_back(std::move(c)); } rtpcs(in, n.rtpcs); break; }
    case EFFECT: { n.type = in.u32(); uint32_t size = in.count(in.u32(), 1); if (n.type == 0x00650002 && size >= 12) { n.silence = in.f32(); n.silenceLow = in.f32(); n.silenceHigh = in.f32(); } in.p = in.e; break; }
    case DIALOGUE: { in.u8(); arguments(in, n.path); uint32_t size = in.u32(); in.u8(); size = in.count(size, 1); n.tree = tree(in.p, size, (uint32_t)n.path.size()); in.p = in.e; break; }
    default: in.p = in.e; }
    return !in.bad && in.p == in.e;
}
}
bool Bank::part(const char *tag, const uint8_t *p, size_t size) {
    In in{p, p + size, (int)version}; auto is = [&](const char *t) { return !strcmp(tag, t); };
    if (is("BKHD")) { version = in.u32(); id = in.u32(); language = in.u32(); feedback = in.u32() & 1; return version >= 88 && version <= 172 && !in.bad; }
    if (!version) return false;
    if (is("DIDX")) for (size_t i = 0; i + 12 <= size; i += 12) { uint32_t m = in.u32(), at = in.u32(), n = in.u32(); media[m] = {at, n}; }
    if (is("STMG")) {
        if (version > 140) in.u16(); in.f32(); in.u16(); if (version > 126) in.u16(); if (version > 154) in.f32();
        uint32_t n = in.count(in.u32(), 12); while (n-- && !in.bad) { uint32_t g = in.u32(); stateTimes[g] = in.s32(); uint32_t k = in.count(in.u32(), 12); while (k--) { uint32_t a = in.u32(), b = in.u32(); stateChanges[{g, (uint64_t)a << 32 | b}] = in.s32(); } }
        n = in.count(in.u32(), 12); while (n-- && !in.bad) { auto &m = mapped[in.u32()]; m.param = in.u32(); if (version > 89) in.u8(); uint32_t k = in.count(in.u32(), 12); while (k--) { float x = in.f32(); uint32_t to = in.u32(); in.u32(); m.steps.push_back({x, to}); } }
        n = in.count(in.u32(), 8); while (n-- && !in.bad) { uint32_t r = in.u32(); params.push_back({r, in.f32()}); if (version > 89) { in.skip(12); if (int b = in.u8()) builtIn[r] = b; } }
    }
    if (is("HIRC")) {
        uint32_t n = in.count(in.u32(), 9); while (n-- && !in.bad) {
            int kind = in.u8(); uint32_t len = in.count(in.u32(), 1); if (len < 4) break; In one{in.p, in.p + len, (int)version}; in.skip(len); auto o = std::make_shared<Node>(); o->id = one.u32(); if (!object(one, *o, kind, feedback)) misread++; nodes[o->id] = std::move(o);
        }
    }
    return true;
}
}
