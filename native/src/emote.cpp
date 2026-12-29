// emote.cpp : moving characters of the E-mote kind (.psb), for games that bring M2's own library for PCs.
//
// The game's C# part keeps drawing: each frame it asks for a list of commands (mesh, picture, blend mode, mask) and turns them
// into Unity meshes. This file reads the character, works out the pose and writes that list, behind the same function names.
//
// Written from the file format, not from M2's library. How the format works (container, how layers inherit, bent meshes,
// timeline keys) comes from GeMote, https://github.com/HeavyNotFat/pygemote, MIT, Copyright (c) 2026 巧克力Chocola.
// Masks, colours, blinking and the swinging of hair, bust and clothes are Unidroid's own. The formulas for swinging are the
// ones for which the resting state stored in each file stands still.
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <zlib.h>
#include <algorithm>
#include <map>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

typedef std::string Str;
typedef std::vector<uint8_t> Bytes;

// ---------------------------------------------------------------- container

struct Value;
typedef std::vector<std::pair<const char *, Value>> Fields;
struct Value {
    enum Kind : uint8_t { None, Number, Text, List, Object, Chunk } kind = None;
    bool extra = false;
    double number = 0;                      // also the chunk's index
    const char *text = "";
    std::shared_ptr<std::vector<Value>> list;
    std::shared_ptr<Fields> fields;

    const Value &operator[](const char *name) const {
        if (fields) for (auto &f : *fields) if (!strcmp(f.first, name)) return f.second;
        static const Value nothing; return nothing;
    }
    const Value &at(size_t i) const { static const Value nothing; return list && i < list->size() ? (*list)[i] : nothing; }
    size_t size() const { return list ? list->size() : fields ? fields->size() : 0; }
    float f(float otherwise = 0) const { return kind == Number ? (float)number : otherwise; }
    int i(int otherwise = 0) const { return kind == Number ? (int)(int64_t)number : otherwise; }
    explicit operator bool() const { return kind != None; }
};

bool lz4(const uint8_t *p, const uint8_t *e, Bytes &out) {     // one LZ4 frame
    if (e - p < 7) return false;
    uint8_t flags = p[4]; p += 6 + (flags & 8 ? 8 : 0) + (flags & 1 ? 4 : 0) + 1;
    while (e - p >= 4) {
        uint32_t n; memcpy(&n, p, 4); p += 4; if (!n) return true;
        bool raw = n >> 31; n &= 0x7fffffff; if (n > (size_t)(e - p)) return false;
        const uint8_t *q = p, *end = p + n;
        if (raw) out.insert(out.end(), q, end);
        else while (q < end) {
            uint8_t token = *q++; size_t literal = token >> 4;
            if (literal == 15) { uint8_t b; do { if (q >= end) return false; b = *q++; literal += b; } while (b == 255); }
            if (literal > (size_t)(end - q)) return false;
            out.insert(out.end(), q, q + literal); q += literal; if (q >= end) break;
            if (end - q < 2) return false;
            size_t back = q[0] | q[1] << 8, length = (token & 15) + 4; q += 2;
            if (length == 19) { uint8_t b; do { if (q >= end) return false; b = *q++; length += b; } while (b == 255); }
            if (!back || back > out.size() || out.size() + length > (512u << 20)) return false;
            for (size_t at = out.size() - back; length--; at++) { uint8_t b = out[at]; out.push_back(b); }
        }
        p = end + (flags & 16 ? 4 : 0);
    }
    return false;
}

bool inflated(const uint8_t *p, size_t n, int bits, Bytes &out) {
    z_stream z; memset(&z, 0, sizeof z); if (inflateInit2(&z, bits) != Z_OK) return false;
    z.next_in = (Bytef *)p; z.avail_in = (uInt)n; int r = Z_OK; out.clear();
    while (r == Z_OK) {
        size_t had = out.size(); if (had > (512u << 20)) break;
        out.resize(had + std::max<size_t>(65536, n)); z.next_out = out.data() + had; z.avail_out = (uInt)(out.size() - had);
        r = inflate(&z, Z_NO_FLUSH); out.resize(out.size() - z.avail_out);
        if (r == Z_BUF_ERROR) break;
    }
    inflateEnd(&z); return r == Z_STREAM_END;
}

struct Cipher {
    uint32_t a = 123456789, b = 362436069, c = 521288629, d, word = 0; int left = 0;
    explicit Cipher(uint32_t key) : d(key) {}
    void run(uint8_t *p, size_t n) {
        for (; n--; p++) {
            if (!word) { uint32_t t = a ^ a << 11; a = b; b = c; c = d; d = word = d ^ d >> 19 ^ t ^ t >> 8; }
            *p ^= (uint8_t)word; word >>= 8;
        }
    }
};

class Psb {
public:
    Bytes data; Value root; std::vector<std::pair<uint32_t, uint32_t>> chunks, extras;

    bool open(const uint8_t *p, size_t n) {
        if (n < 40) return false;
        if (!memcmp(p, "\x04\x22\x4D\x18", 4)) { if (!lz4(p, p + n, data)) return false; }
        else if (!memcmp(p, "PSZ", 4)) { if (!inflated(p + 16, n - 16, 15, data)) return false; }
        else if (!memcmp(p, "mdf", 3) || !memcmp(p, "MDF", 3)) {
            if (!inflated(p + 8, n - 8, 15, data) && !inflated(p + 10, n - 10, -15, data)) return false;
        } else data.assign(p, p + n);
        if (data.size() < 40 || memcmp(data.data(), "PSB", 4)) return false;
        version = data[4] | data[5] << 8; if (version < 2 || version > 4) return false;
        size_t head = version == 2 ? 40 : version == 3 ? 44 : 56; if (data.size() < head) return false;
        if (data[6] | data[7]) {            // the header's first word is its own length, which gives the key away
            uint32_t t = 123456789u ^ 123456789u << 11, word = u32(8) ^ (uint32_t)head ^ t ^ t >> 8;
            uint32_t key = word ^ word >> 19;
            Cipher c(key); c.run(data.data() + 8, head - 8);
            if (u32(8) == head && !plain(head) && u32(24) > head && u32(24) <= data.size()) c.run(data.data() + head, u32(24) - head);
        }
        if (u32(8) != head || !plain(head)) return false;
        size_t at = u32(12); std::vector<uint32_t> charset, tree, index;
        if (!array(at, charset) || !array(at, tree) || !array(at, index)) return false;
        names.resize(index.size());
        for (size_t i = 0; i < index.size(); i++) {
            if (index[i] >= tree.size()) return false;
            Str s;
            for (uint32_t node = tree[index[i]], guard = 0; node && guard < 1024; guard++) {
                if (node >= tree.size() || tree[node] >= charset.size()) return false;
                uint32_t code = tree[node]; s += (char)(node - charset[code]); node = code;
            }
            std::reverse(s.begin(), s.end()); names[i] = s;
        }
        at = u32(16); if (!array(at, strings)) return false;
        textAt = u32(20);
        if (!table(u32(24), u32(28), u32(32), chunks)) return false;
        if (version >= 4) table(u32(44), u32(48), u32(52), extras);
        at = u32(36); return value(at, root, 0) && root.kind == Value::Object;
    }
    const uint8_t *chunk(const Value &v, size_t &n) const {
        auto &t = v.extra ? extras : chunks; size_t i = (size_t)v.number;
        if (v.kind != Value::Chunk || i >= t.size()) { n = 0; return nullptr; }
        n = t[i].second; return data.data() + t[i].first;
    }
private:
    int version = 0; std::vector<Str> names; std::vector<uint32_t> strings; size_t textAt = 0;

    uint32_t u32(size_t at) const { uint32_t v = 0; if (at + 4 <= data.size()) memcpy(&v, &data[at], 4); return v; }
    bool plain(size_t at) const {
        if (at >= data.size() || data[at] < 0x0D || data[at] > 0x14) return false;
        size_t next = at + 1 + (data[at] - 0x0C); return next < data.size() && data[next] >= 0x0D && data[next] <= 0x14;
    }
    uint64_t whole(size_t at, int width) const { uint64_t v = 0; memcpy(&v, &data[at], width); return v; }
    bool array(size_t &at, std::vector<uint32_t> &out) const {
        if (at >= data.size() || data[at] < 0x0D || data[at] > 0x14) return false;
        int width = data[at++] - 0x0C; if (at + width + 1 > data.size()) return false;
        uint64_t n = whole(at, width); at += width; int each = data[at++] - 0x0C;
        if (each < 0 || each > 8 || (each && n > (data.size() - at) / each) || n > (1u << 26)) return false;
        out.resize(n); for (auto &v : out) { v = each ? (uint32_t)whole(at, each) : 0; at += each; }
        return true;
    }
    bool table(size_t offsets, size_t lengths, size_t base, std::vector<std::pair<uint32_t, uint32_t>> &out) const {
        std::vector<uint32_t> o, l; if (!array(offsets, o) || !array(lengths, l) || o.size() != l.size()) return false;
        for (size_t i = 0; i < o.size(); i++) {
            if (base + o[i] + (uint64_t)l[i] > data.size()) return false;
            out.push_back({(uint32_t)(base + o[i]), l[i]});
        }
        return true;
    }
    bool value(size_t at, Value &v, int depth) const {
        if (at >= data.size() || depth > 200) return false;
        uint8_t t = data[at++]; int width;
        auto fits = [&](size_t n) { return at + n <= data.size(); };
        if (t <= 1) return true;
        if (t <= 0x0C) {
            v.kind = Value::Number; if (t < 4) { v.number = t == 3; return true; }
            width = t - 4; if (!fits(width)) return false;
            if (width) { int64_t n = (int64_t)(whole(at, width) << (64 - 8 * width)) >> (64 - 8 * width); v.number = (double)n; }
            return true;
        }
        if (t <= 0x14) {
            std::vector<uint32_t> a; at--; if (!array(at, a)) return false;
            v.kind = Value::List; v.list = std::make_shared<std::vector<Value>>(a.size());
            for (size_t i = 0; i < a.size(); i++) { (*v.list)[i].kind = Value::Number; (*v.list)[i].number = a[i]; }
            return true;
        }
        if (t <= 0x18) {
            width = t - 0x14; if (!fits(width)) return false; size_t i = whole(at, width);
            if (i >= strings.size() || textAt + strings[i] >= data.size()) return false;
            size_t from = textAt + strings[i]; if (!memchr(&data[from], 0, data.size() - from)) return false;
            v.kind = Value::Text; v.text = (const char *)&data[from]; return true;
        }
        if (t <= 0x1C || (t >= 0x22 && t <= 0x25)) {
            v.extra = t > 0x1C; width = t - (v.extra ? 0x21 : 0x18); if (!fits(width)) return false;
            v.kind = Value::Chunk; v.number = (double)whole(at, width); return true;
        }
        if (t == 0x1D) { v.kind = Value::Number; return true; }
        if (t == 0x1E) { float f; if (!fits(4)) return false; memcpy(&f, &data[at], 4); v.kind = Value::Number; v.number = f; return true; }
        if (t == 0x1F) { if (!fits(8)) return false; memcpy(&v.number, &data[at], 8); v.kind = Value::Number; return true; }
        std::vector<uint32_t> keys, offsets;
        if (t == 0x20) {
            if (!array(at, offsets)) return false;
            v.kind = Value::List; v.list = std::make_shared<std::vector<Value>>(offsets.size());
            for (size_t i = 0; i < offsets.size(); i++) if (!value(at + offsets[i], (*v.list)[i], depth + 1)) return false;
            return true;
        }
        if (t == 0x21) {
            if (!array(at, keys) || !array(at, offsets) || keys.size() != offsets.size()) return false;
            v.kind = Value::Object; v.fields = std::make_shared<Fields>(keys.size());
            for (size_t i = 0; i < keys.size(); i++) {
                if (keys[i] >= names.size()) return false;
                (*v.fields)[i].first = names[keys[i]].c_str();
                if (!value(at + offsets[i], (*v.fields)[i].second, depth + 1)) return false;
            }
            return true;
        }
        return false;
    }
};

// ---------------------------------------------------------------- the character, ready for drawing

struct Picture { int texture; float left, top, width, height, x, y; };
struct Texture { float width = 1, height = 1; const Psb *file = nullptr; Value pixel; bool blueFirst = false; Str type; int ast = 0; };

enum Source : uint8_t { NoSource, Blank, Image, Motion_ };
struct Key {
    float time = 0; bool glides = false, shown = false, flipX = false, flipY = false; Source source = NoSource;
    int index = 0, blend = 16; uint32_t color = 0x808080FF;
    float x = 0, y = 0, z = 0, angle = 0, scaleX = 1, scaleY = 1, slantX = 0, slantY = 0, opacity = 255, offsetX = 0, offsetY = 0;
    float start = 0, parameter = 0; float blank[4] = {0, 0, 0, 0};
    int bend = -1;                          // into Model::bends, 32 numbers each
};
struct Control { int variable = -1; float begin = 0, end = 0, steps = 0; bool whole = false; };
struct Layer {
    int type = 0, inherit = 0x7FC, control = -1, sync = 0, stencil = 0, probe = -1; bool bends = false, combine = false;
    uint8_t order[4] = {0, 3, 2, 1};
    std::vector<Key> keys; std::vector<int> children, masks; Str label;
};
struct Motion {
    std::vector<Layer> layers; std::vector<int> roots; std::vector<Control> controls; int control = -1; float last = 0, loop = -1;
    struct Order { float time; std::vector<int> front; }; std::vector<Order> orders;
};

struct Track { int variable; std::vector<std::array<float, 3>> keys; float end; };     // time, value, easing
struct Timeline { Str label; bool diff = false; float last = -1, begin = -1, end = -1, frames = 0; std::vector<Track> tracks; };

struct Swing {                              // hair, clothes and ribbons (two weights on a string) or bust (one on a spring)
    bool bust = false; int kind = 0, probe = -1, lr = -1, lrm = -1, ud = -1;
    float gravity = 0, frictionX = 0, frictionY = 0, spring = 0, length[2] = {0, 0}, scaleX[2] = {0, 0}, scaleY[2] = {0, 0}, bound = .5f, wave = 0, waveSpeed = 0;
    float px[2] = {0, 0}, py[2] = {0, 0}, vx[2] = {0, 0}, vy[2] = {0, 0}, rest = 0, phase = 0; bool known = false; float atX = 0, atY = 0;
};
struct Blink { int variable; float begin, end, frames, least, most, wait = 60, at = -1; };
struct Path { std::vector<std::pair<float, float>> edges; std::vector<float> nodes; };
struct Selector { int variable; std::vector<std::array<float, 3>> options; std::vector<float> now; bool ready = false; };
struct Clamp { int lr, ud; bool round; float least, most; };

struct Variable {
    Str label; float value = 0, from = 0, to = 0, at = 0, frames = 0, easing = 0; bool instant = false, smooth = false; int path = -1;
    float slip = 0, slipAt = 0; std::map<Str, std::array<float, 6>> extra;      // now, from, to, at, frames, easing
};

struct Glide {                              // a number on its way to another one
    float value = 0, from = 0, to = 0, at = 0, frames = 0, easing = 0;
    explicit Glide(float v = 0) : value(v), from(v), to(v) {}
    void set(float v, float n, float e) { if (n > 0) { from = value; to = v; at = 0; frames = n; easing = e; } else { value = from = to = v; frames = 0; } }
    bool step(float n);
};

float ease(float t, float e) { return e > 0 ? powf(t, 1 + e) : e < 0 ? powf(t, 1 / (1 - e)) : t; }
bool Glide::step(float n) {
    if (frames <= 0) return false;
    at += n; if (at >= frames) { value = to; frames = 0; } else value = from + (to - from) * ease(at / frames, easing);
    return true;
}

struct Playing { int timeline; int flags; float at; Glide ratio{1}; bool stops = false, done = false; std::vector<float> first; };

// ---------------------------------------------------------------- drawing

struct Pose { float a = 1, b = 0, c = 0, d = 1, x = 0, y = 0, z = 0, opacity = 1; float angle = 0, sx = 1, sy = 1, kx = 0, ky = 0; bool fx = false, fy = false; };
struct Box { float w, h, x, y; };
struct Bender {                             // a bent area that carries along what lies on it
    float p[32]; float ia, ib, ic, id, x, y; Box box; int parent; bool active, rigid;
};
struct Link { int parent, inherited, bender = -1, own = -1; bool combine, rigid, active = false; int chain() const { return bender >= 0 ? bender : inherited; } };
struct Part { int texture, blend, mask, first, count, index, indices; float z, l, t, r, b; int rank; };
struct Mask { int parent, stencil, motion, groups; const Layer *layer; int own; };

const float FLAT[32] = {0, 0, 1 / 3.f, 0, 2 / 3.f, 0, 1, 0, 0, 1 / 3.f, 1 / 3.f, 1 / 3.f, 2 / 3.f, 1 / 3.f, 1, 1 / 3.f,
                        0, 2 / 3.f, 1 / 3.f, 2 / 3.f, 2 / 3.f, 2 / 3.f, 1, 2 / 3.f, 0, 1, 1 / 3.f, 1, 2 / 3.f, 1, 1, 1};

inline void bezier(float t, float *w) { float s = 1 - t; w[0] = s * s * s; w[1] = 3 * t * s * s; w[2] = 3 * t * t * s; w[3] = t * t * t; }
inline void surface(const float *p, float u, float v, float &x, float &y) {
    float a[4], b[4]; bezier(u, a); bezier(v, b); x = y = 0;
    for (int r = 0; r < 4; r++) {
        const float *q = p + r * 8;
        x += b[r] * (a[0] * q[0] + a[1] * q[2] + a[2] * q[4] + a[3] * q[6]);
        y += b[r] * (a[0] * q[1] + a[1] * q[3] + a[2] * q[5] + a[3] * q[7]);
    }
}

class Player {
public:
    std::vector<std::unique_ptr<Psb>> files;
    std::vector<Texture> textures; std::vector<Picture> pictures; std::vector<Motion> motions; std::vector<float> bends;
    std::vector<Variable> variables; std::unordered_map<Str, int> variableByName;
    std::vector<Timeline> timelines; std::vector<int> mains, diffs; std::vector<Playing> playing;
    struct Listed { Str label; std::vector<std::pair<float, Str>> frames; }; std::vector<Listed> listed;
    std::vector<std::pair<Str, float>> profile; float height = 0; uint32_t clearColor = 0;
    int base = -1; float unit = 1; bool original = false;
    Glide x, y, scale{1}, rot, gray, color[4]{Glide(.5f), Glide(.5f), Glide(.5f), Glide(1)}, outerRot, force[3][2];
    float swingScale[3] = {1, 1, 1}, division = 1, wind[5] = {0, 0, 0, 0, 0}, windAt = 0, windPower = 0;
    std::vector<uint32_t> out;

    // "scale" in a file says how much smaller than its original it was saved; only on request it counts
    float size() const { return original ? 1 / unit : 1; }
    bool open(const struct Ref *refs, int n);
    void play(int timeline, int flags);
    void stop(int timeline);
    Playing *find(int timeline) { for (auto &p : playing) if (p.timeline == timeline) return &p; return nullptr; }
    int timeline(const char *label) const { for (size_t i = 0; i < timelines.size(); i++) if (label && timelines[i].label == label) return (int)i; return -1; }
    int variable(const char *label) {
        auto f = variableByName.find(label); if (f != variableByName.end()) return f->second;
        Variable v; v.label = label; variables.push_back(v); now.push_back(0); return variableByName[label] = (int)variables.size() - 1;
    }
    void set(int variable, float value, float frames, float easing);
    void update(float frames);
    void settle();
    void draw();
    bool moving() const {
        for (auto &v : variables) if (v.frames > 0) return true;
        for (auto &p : playing) if (!p.done && timelines[p.timeline].end <= timelines[p.timeline].begin) return true;
        return false;
    }
private:
    std::vector<float> now, drawn; std::vector<Swing> swings; std::vector<Blink> blinks; std::vector<Path> paths;
    std::vector<Selector> selectors; std::vector<Clamp> clamps; std::vector<std::pair<Str, int>> probes; std::vector<std::array<float, 3>> probed;
    uint32_t seed = 0x2545F491; float left = 0, clock = 0; bool fresh = true, stale = true;

    // working storage of one drawing, kept so that no frame has to ask for memory
    std::vector<Bender> benders; std::vector<Link> links; std::vector<std::array<float, 32>> own; std::vector<Part> parts, shapes;
    std::vector<Mask> masks; std::vector<std::pair<int, int>> groups; std::vector<int> rank, order, sorted;
    std::vector<float> points, uv; std::vector<uint32_t> tint; std::vector<int> index;
    std::unordered_map<Str, int> motionByName, pictureByName;

    float random() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return (seed >> 8) / 16777216.f; }
    int named(const Value &label) { return label.kind == Value::Text && *label.text ? variable(label.text) : -1; }
    int probe(const Value &label) {
        if (label.kind != Value::Text) return -1;
        for (size_t i = 0; i < probes.size(); i++) if (probes[i].first == label.text) return (int)i;
        probes.push_back({label.text, 0}); probed.push_back({0, 0, 0}); return (int)probes.size() - 1;
    }
    void readLayer(const Value &v, Motion &m, int at);
    void readMeta(const Value &meta);
    void advance(float n);
    void swing(Swing &s);
    void work();
    void visitMotion(int motion, float frame, const Pose &parent, int link, int mask, int depth);
    void visitLayer(int motion, int layer, float frame, const Pose &parent, int link, int mask, int groupsAt, int depth);
    void sprite(const Layer &l, const Key &a, const Key &b, float f, const Pose &pose, int link, int mask);
    void bend(int link, float &px, float &py, float ax, float ay, bool moved);
    int tail(const Link &l) const;
    float mapped(const Motion &m, int control, float frame) const;
    void warp(const Bender &b, float &px, float &py) const {
        float dx = px - b.x, dy = py - b.y, u = (b.ia * dx + b.ib * dy + b.box.x) / b.box.w, v = (b.ic * dx + b.id * dy + b.box.y) / b.box.h;
        surface(b.p, u, v, px, py);
    }
    void command(uint32_t type, std::initializer_list<uint32_t> v) { out.push_back(type); out.push_back((uint32_t)v.size() * 4); out.insert(out.end(), v); }
    static uint32_t raw(float f) { uint32_t u; memcpy(&u, &f, 4); return u; }
    void mesh(const int *which, int n, const std::vector<Part> &from);
};

// ---------------------------------------------------------------- reading

void Player::readLayer(const Value &v, Motion &m, int at) {
    {
        Layer &l = m.layers[at]; l.label = v["label"].text; l.type = v["type"].i(); l.inherit = v["inheritMask"].i(0x7FC);
        if (v["parameterize"]) l.control = v["parameterize"].i(-1);
        l.bends = v["meshTransform"].i() == 1; l.combine = v["meshCombine"].i() != 0; l.sync = v["meshSyncChildMask"].i();
        l.stencil = l.type == 12 ? v["stencilType"].i() : 0;
        for (int i = 0; i < 4 && v["transformOrder"].size() >= 4; i++) l.order[i] = (uint8_t)v["transformOrder"].at(i).i();
        const Value &keys = v["frameList"];
        for (size_t i = 0; i < keys.size(); i++) {
            const Value &k = keys.at(i), &c = k["content"]; Key o; o.time = k["time"].f(); o.glides = k["type"].i() == 3;
            if (c.kind == Value::Object) {
                o.shown = true; const Value &p = c["coord"]; o.x = p.at(0).f(); o.y = p.at(1).f(); o.z = p.at(2).f();
                o.angle = c["angle"].f(); o.scaleX = c["zx"].f(1); o.scaleY = c["zy"].f(1); o.slantX = c["sx"].f(); o.slantY = c["sy"].f();
                o.opacity = c["opa"].f(255); o.offsetX = c["ox"].f(); o.offsetY = c["oy"].f(); o.flipX = c["fx"].i() != 0; o.flipY = c["fy"].i() != 0;
                o.blend = c["bm"].i(16); if (c["color"].kind == Value::Number) o.color = (uint32_t)(int64_t)c["color"].number;
                else if (c["color"].size()) o.color = (uint32_t)(int64_t)c["color"].at(0).number;
                const Value &b = c["mesh"]["bp"];
                if (b.size() >= 32) { o.bend = (int)bends.size(); for (int j = 0; j < 32; j++) bends.push_back(b.at(j).f()); }
                const char *src = c["src"].text, *icon = c["icon"].text; o.start = c["motion"]["timeOffset"].f(); o.parameter = c["bp"].f();
                if (l.type == 3) {
                    if (!strncmp(src, "motion/", 7) && !*icon) { src += 7; const char *cut = strchr(src, '/'); if (cut) { Str s(src, cut - src); auto f = motionByName.find(s + "/" + (cut + 1)); if (f != motionByName.end()) { o.source = Motion_; o.index = f->second; } } }
                    else { auto f = motionByName.find(Str(src) + "/" + icon); if (f != motionByName.end()) { o.source = Motion_; o.index = f->second; } }
                } else if (!strcmp(src, "blank")) {
                    float n[4]; const char *s = icon; int got = 0;
                    for (; got < 4 && *s; got++) { char *e; n[got] = strtof(s, &e); if (e == s) break; s = *e == ':' ? e + 1 : e; }
                    if (got == 4 && n[0] > 0 && n[1] > 0) { o.source = Blank; memcpy(o.blank, n, sizeof n); }
                } else if (*src || *icon) {
                    auto f = pictureByName.find(Str(src) + "/" + icon); if (f == pictureByName.end()) f = pictureByName.find(Str("/") + icon);
                    if (f != pictureByName.end()) { o.source = Image; o.index = f->second; }
                }
            }
            l.keys.push_back(o);
        }
    }
    const Value &children = v["children"];
    for (size_t i = 0; i < children.size(); i++) if (children.at(i).kind == Value::Object) {
        int next = (int)m.layers.size(); m.layers.emplace_back(); m.layers[at].children.push_back(next); readLayer(children.at(i), m, next);
    }
}

struct Ref { const uint8_t *data; int32_t size; };

bool Player::open(const Ref *refs, int n) {
    for (int i = 0; i < n; i++) if (refs[i].data && refs[i].size > 0) {
        std::unique_ptr<Psb> f(new Psb); if (f->open(refs[i].data, refs[i].size)) files.push_back(std::move(f)); else if (!i) return false;
    }
    if (files.empty()) return false;
    for (auto &file : files) {              // pictures first, then the names of all motions, then their layers
        const Value &sources = file->root["source"]; Str spec = file->root["spec"].text;
        if (sources.fields) for (auto &s : *sources.fields) {
            const Value &t = s.second["texture"], &icons = s.second["icon"]; int texture = -1;
            auto add = [&](const Value &v) {
                Texture o; o.width = std::max(1.f, v["width"].f(1)); o.height = std::max(1.f, v["height"].f(1)); o.file = file.get();
                o.pixel = v["pixel"]; o.type = v["type"].text; o.ast = v["ast"].i(); o.blueFirst = spec == "win" || spec == "krkr"; textures.push_back(o); return (int)textures.size() - 1;
            };
            if (t.kind == Value::Object) texture = add(t);
            if (icons.fields) for (auto &i : *icons.fields) {
                const Value &v = i.second; int own = texture; if (own < 0) { if (v["pixel"].kind != Value::Chunk) continue; own = add(v); }
                bool single = texture < 0;
                pictures.push_back({own, single ? 0 : v["left"].f(), single ? 0 : v["top"].f(), v["width"].f(), v["height"].f(), v["originX"].f(), v["originY"].f()});
                pictureByName.emplace(s.first + Str("/") + i.first, (int)pictures.size() - 1); pictureByName.emplace(Str("/") + i.first, (int)pictures.size() - 1);
            }
        }
        const Value &objects = file->root["object"];
        if (objects.fields) for (auto &o : *objects.fields) if (o.second["motion"].fields) for (auto &m : *o.second["motion"].fields)
            motionByName.emplace(o.first + Str("/") + m.first, (int)motionByName.size());
    }
    motions.resize(motionByName.size()); std::vector<char> read(motions.size());
    const Value *meta = nullptr;
    for (auto &file : files) {
        const Value &m = file->root["metadata"]; if (!meta && m["base"]["motion"]) meta = &m;
    }
    if (!meta) meta = &files[0]->root["metadata"];
    readMeta(*meta);                        // the variables' order and which layers hair hangs on have to be known by then
    for (auto &file : files) {
        const Value &objects = file->root["object"];
        if (objects.fields) for (auto &o : *objects.fields) if (o.second["motion"].fields) for (auto &e : *o.second["motion"].fields) {
            int at = motionByName[o.first + Str("/") + e.first]; if (read[at]) continue;
            read[at] = 1; Motion &m = motions[at]; const Value &v = e.second;
            m.last = v["lastTime"].f(); m.loop = v["loopTime"].f(-1); if (v["parameterize"]) m.control = v["parameterize"].i(-1);
            for (size_t i = 0; i < v["parameter"].size(); i++) {
                const Value &p = v["parameter"].at(i); Control c; c.begin = p["rangeBegin"].f(); c.end = p["rangeEnd"].f(); c.steps = p["division"].f(); c.whole = p["discretization"].i() != 0;
                if (p["enabled"].i(1)) c.variable = named(p["id"]); m.controls.push_back(c);
            }
            for (size_t i = 0; i < v["layer"].size(); i++) if (v["layer"].at(i).kind == Value::Object) {
                int next = (int)m.layers.size(); m.layers.emplace_back(); m.roots.push_back(next); readLayer(v["layer"].at(i), m, next);
            }
            for (size_t i = 0; i < v["priority"].size(); i++) {
                const Value &p = v["priority"].at(i), &c = p["content"]; Motion::Order r; r.time = p["time"].f();
                bool natural = c.size() != m.layers.size(); std::vector<char> seen(m.layers.size());
                for (size_t j = 0; j < c.size() && !natural; j++) { int k = c.at(j).i(-1); if (k < 0 || k >= (int)seen.size() || seen[k]) natural = true; else { seen[k] = 1; r.front.push_back(k); } }
                if (!natural) { natural = true; for (size_t j = 0; j < r.front.size(); j++) if (r.front[j] != (int)(r.front.size() - 1 - j)) natural = false; }
                if (natural) r.front.clear();
                m.orders.push_back(std::move(r));
            }
            for (auto &l : m.layers) {
                for (size_t i = 0; i < probes.size(); i++) if (probes[i].first == l.label) { l.probe = (int)i; probes[i].second++; }
            }
            // which layers form a mask: named ones of the same motion
            struct Find { static void masks(const Value &v, Motion &m, int &at) {
                Layer &l = m.layers[at++]; const Value &names = v["stencilCompositeMaskLayerList"];
                if (l.stencil & 4) for (size_t i = 0; i < names.size(); i++) for (size_t j = 0; j < m.layers.size(); j++) if (m.layers[j].label == names.at(i).text) l.masks.push_back((int)j);
                const Value &c = v["children"]; for (size_t i = 0; i < c.size(); i++) if (c.at(i).kind == Value::Object) masks(c.at(i), m, at);
            } };
            int walk = 0; for (size_t i = 0; i < v["layer"].size(); i++) if (v["layer"].at(i).kind == Value::Object) Find::masks(v["layer"].at(i), m, walk);
        }
    }
    auto b = motionByName.find(Str((*meta)["base"]["chara"].text) + "/" + (*meta)["base"]["motion"].text);
    base = b != motionByName.end() ? b->second : motions.empty() ? -1 : 0;
    for (auto &file : files) file->root = Value(), file->chunks.shrink_to_fit();
    for (size_t i = 0; i < probes.size(); i++) if (!probes[i].second) probed[i][2] = 1;     // hangs on nothing: only outer forces move it
    now.assign(variables.size(), 0); return base >= 0;
}

void Player::readMeta(const Value &meta) {
    unit = meta["scale"].f(1); if (!(unit > 0)) unit = 1;
    const Value &c = meta["suitableClearColor"];
    clearColor = ((uint32_t)c["r"].i() & 255) << 24 | (c["g"].i() & 255) << 16 | (c["b"].i() & 255) << 8 | (c["a"].i() & 255);
    const Value &marks = meta["charaProfile"]["pixelMarker"]; height = meta["charaProfile"]["height"].f();
    if (marks.fields) for (auto &m : *marks.fields) profile.push_back({m.first, m.second.f()});
    for (size_t i = 0; i < meta["variableList"].size(); i++) {
        const Value &v = meta["variableList"].at(i); Listed l; l.label = v["label"].text; named(v["label"]);
        for (size_t j = 0; j < v["frameList"].size(); j++) l.frames.push_back({v["frameList"].at(j)["frame"].f(), v["frameList"].at(j)["label"].text});
        listed.push_back(l);
    }
    for (size_t i = 0; i < meta["timelineControl"].size(); i++) {
        const Value &v = meta["timelineControl"].at(i); Timeline t; t.label = v["label"].text; t.diff = v["diff"].i() != 0;
        t.last = v["lastTime"].f(-1); t.begin = v["loopBegin"].f(-1); t.end = v["loopEnd"].f(-1);
        for (size_t j = 0; j < v["variableList"].size(); j++) {
            const Value &w = v["variableList"].at(j); Track k; k.variable = named(w["label"]); k.end = 0;
            for (size_t f = 0; f < w["frameList"].size(); f++) {
                const Value &key = w["frameList"].at(f); float time = key["time"].f(); k.end = std::max(k.end, time);
                if (key["content"].kind == Value::Object) k.keys.push_back({time, key["content"]["value"].f(), key["content"]["easing"].f()});
            }
            t.frames = std::max(t.frames, k.end); if (k.variable >= 0 && !k.keys.empty()) t.tracks.push_back(k);
        }
        (t.diff ? diffs : mains).push_back((int)timelines.size()); timelines.push_back(std::move(t));
    }
    auto swings_ = [&](const char *name, int kind) {
        for (size_t i = 0; i < meta[name].size(); i++) {
            const Value &v = meta[name].at(i); if (!v["enabled"].i(1)) continue;
            Swing s; s.kind = kind; s.bust = kind == 0; s.probe = probe(v["baseLayer"]); s.lr = named(v["var_lr"]); s.lrm = named(v["var_lrm"]); s.ud = named(v["var_ud"]);
            s.gravity = v["gravity"].f();
            if (s.bust) {
                s.frictionX = s.frictionY = v["friction"].f(); s.spring = v["spring"].f(); s.scaleX[0] = v["scale_x"].f(); s.scaleY[0] = v["scale_y"].f();
                if (!(s.spring > 0)) continue;
            } else {
                s.frictionX = v["friction_x"].f(); s.frictionY = v["friction_y"].f(); s.spring = v["b_rate"].f(); s.bound = v["v_bound"].f(.5f); s.wave = v["bend_vol"].f(); s.waveSpeed = v["bend_spd"].f();
                for (int j = 0; j < 2; j++) { s.length[j] = v["length"].at(j).f(); s.scaleX[j] = v["scale_x"].at(j).f(); s.scaleY[j] = v["scale_y"].at(j).f(); }
                if (!(s.spring > 0) || !(s.length[1] > 0)) continue;
            }
            s.rest = s.gravity / s.spring; swings.push_back(s);
        }
    };
    swings_("bustControl", 0); swings_("hairControl", 1); swings_("partsControl", 2);
    for (size_t i = 0; i < meta["eyeControl"].size(); i++) {
        const Value &v = meta["eyeControl"].at(i); if (!v["enabled"].i(1) || !v["blinkEnabled"].i()) continue;
        Blink b; b.variable = named(v["label"]); b.begin = v["beginFrame"].f(); b.end = v["endFrame"].f(); b.frames = std::max(4.f, v["blinkFrameCount"].f(12));
        b.least = v["blinkIntervalMin"].f(60); b.most = std::max(b.least, v["blinkIntervalMax"].f(240)); if (b.variable >= 0) blinks.push_back(b);
    }
    for (const char *name : {"eyeControl", "eyebrowControl"}) for (size_t i = 0; i < meta[name].size(); i++) {
        const Value &v = meta[name].at(i); int k = named(v["label"]); if (k < 0 || !v["node"].size()) continue;
        Path p;
        for (size_t j = 0; j < v["edge"].size(); j++) p.edges.push_back({v["edge"].at(j).at(0).f(), v["edge"].at(j).at(1).f()});
        for (size_t j = 0; j < v["node"].size(); j++) for (size_t m = 0; m < v["node"].at(j).size(); m++) p.nodes.push_back(v["node"].at(j).at(m).f());
        variables[k].path = (int)paths.size(); paths.push_back(p);
    }
    for (size_t i = 0; i < meta["instantVariableList"].size(); i++) { int k = named(meta["instantVariableList"].at(i)); if (k >= 0) variables[k].instant = true; }
    for (size_t i = 0; i < meta["immediateControl"].size(); i++) if (meta["immediateControl"].at(i)["enabled"].i(1)) { int k = named(meta["immediateControl"].at(i)["label"]); if (k >= 0) variables[k].instant = true; }
    for (size_t i = 0; i < meta["transitionControl"].size(); i++) if (meta["transitionControl"].at(i)["enabled"].i(1)) { int k = named(meta["transitionControl"].at(i)["label"]); if (k >= 0) variables[k].smooth = true; }
    for (size_t i = 0; i < meta["selectorControl"].size(); i++) {
        const Value &v = meta["selectorControl"].at(i); if (!v["enabled"].i(1)) continue;
        Selector s; s.variable = named(v["label"]); if (s.variable < 0) continue;
        for (size_t j = 0; j < v["optionList"].size(); j++) { const Value &o = v["optionList"].at(j); int k = named(o["label"]); if (k >= 0) s.options.push_back({(float)k, o["offValue"].f(), o["onValue"].f()}); }
        s.now.resize(s.options.size()); selectors.push_back(s);
    }
    for (size_t i = 0; i < meta["clampControl"].size(); i++) {
        const Value &v = meta["clampControl"].at(i); if (!v["enabled"].i(1)) continue;
        Clamp k = {named(v["var_lr"]), named(v["var_ud"]), v["type"].i() == 0, v["min"].f(-30), v["max"].f(30)}; if (k.lr >= 0 && k.ud >= 0 && k.least < 0 && k.most > 0) clamps.push_back(k);
    }
}

// ---------------------------------------------------------------- moving

// A key starts a movement to its value, which ends one frame before the next key.
float sample(const Track &t, float at, float value) {
    for (size_t i = 0; i < t.keys.size(); i++) {
        auto &k = t.keys[i]; if (at < k[0]) break;
        float frames = (i + 1 < t.keys.size() ? t.keys[i + 1][0] : t.end) - k[0] - 1, gone = at - k[0] + (i ? 1 : 0);
        if (frames <= 0 || gone >= frames) value = k[1]; else if (gone > 0) value += (k[1] - value) * ease(gone / frames, k[2]);
    }
    return value;
}

void Player::play(int index, int flags) {
    const Timeline &t = timelines[index]; bool diff = flags & 2;
    if (!(flags & 1)) playing.erase(std::remove_if(playing.begin(), playing.end(), [&](const Playing &p) { return !!(p.flags & 2) == diff; }), playing.end());
    stop(index); Playing p; p.timeline = index; p.flags = flags; p.at = 0;
    for (auto &k : t.tracks) {
        Variable &v = variables[k.variable]; p.first.push_back(diff ? 0 : v.value);
        if (diff) continue;
        float to = sample(k, 0, v.value); v.frames = 0;
        if (!fresh && v.smooth && !v.instant && to != v.value) { v.slip += v.value - to; v.slipAt = 0; }
        v.value = to;
    }
    p.done = !diff && !(t.end > t.begin && t.begin >= 0) && std::max(t.last, t.frames) <= 1;
    playing.push_back(std::move(p)); stale = true;
}

void Player::stop(int index) {
    playing.erase(std::remove_if(playing.begin(), playing.end(), [&](const Playing &p) { return p.timeline == index; }), playing.end()); stale = true;
}

void Player::set(int index, float value, float frames, float easing) {
    Variable &v = variables[index]; stale = true;
    if (v.instant && v.path < 0) frames = 0;
    if (frames <= 0) { v.value = v.from = v.to = value; v.frames = 0; return; }
    if (v.frames > 0 && v.to == value) return;
    v.from = v.value; v.to = value; v.at = 0; v.frames = frames; v.easing = easing;
}

// Eyes and eyebrows: one number stands for several faces one after another. From one face to another the way goes over the
// points at which both look the same (closed eyes), not through all the faces in between.
float along(const Path &p, float from, float to, float t) {
    auto edge = [&](float v) { for (size_t i = 0; i < p.edges.size(); i++) if (v >= p.edges[i].first && v <= p.edges[i].second) return (int)i; return -1; };
    int a = edge(from), b = edge(to); if (a >= 0 && a == b) return from + (to - from) * t;
    auto node = [&](float v, int e) { float best = v, far = 1e9f; if (e < 0) return v; for (float n : p.nodes) if (n >= p.edges[e].first && n <= p.edges[e].second && fabsf(n - v) < far) { far = fabsf(n - v); best = n; } return best; };
    float out = node(from, a), in = node(to, b), first = fabsf(out - from), second = fabsf(to - in), way = (first + second) * t;
    if (first + second <= 0) return to;
    return way < first ? from + (out - from) * way / first : second > 0 ? in + (to - in) * (way - first) / second : to;
}

void Player::swing(Swing &s) {              // one sixtieth of a second
    auto &p = probed[s.probe]; float *f[2] = {&force[s.kind][0].value, &force[s.kind][1].value}; if (!p[2]) return;
    if (!s.known) {
        s.known = true; s.atX = p[0]; s.atY = p[1]; s.px[0] = s.px[1] = s.vx[0] = s.vx[1] = s.vy[0] = s.vy[1] = 0;
        s.py[0] = s.bust ? s.rest : s.length[0] + s.rest; s.py[1] = s.py[0] + s.length[1];
    }
    float dx = p[0] - s.atX + *f[0], dy = p[1] - s.atY + *f[1]; s.atX = p[0]; s.atY = p[1];
    // a jump of the whole figure is a change of scene, not a movement
    float most = 200; if (fabsf(dx) > most || fabsf(dy) > most) dx = dy = 0;
    float r = (outerRot.value + rot.value), gx = s.gravity * sinf(r), gy = s.gravity * cosf(r), blow = 0;
    if (windPower != 0) blow = windPower * .05f;
    int weights = s.bust ? 1 : 2;
    for (int i = 0; i < weights; i++) { s.px[i] -= dx; s.py[i] -= dy; }
    if (!s.bust) {
        float x = s.px[1] - s.px[0], y = s.py[1] - s.py[0], n = sqrtf(x * x + y * y);
        if (n > s.length[1]) {              // the string is tight: it pulls the lower weight back, and into motion
            float k = s.length[1] / n - 1; x *= k; y *= k; s.px[1] += x; s.py[1] += y; s.vx[1] += x * s.bound; s.vy[1] += y * s.bound;
        }
        s.vx[1] = (s.vx[1] + gx + blow) * (1 - s.frictionX); s.vy[1] = (s.vy[1] + gy) * (1 - s.frictionY);
    }
    float home = s.bust ? 0 : s.length[0];
    s.vx[0] = (s.vx[0] + gx + blow - s.spring * s.px[0]) * (1 - s.frictionX); s.vy[0] = (s.vy[0] + gy + s.spring * (home - s.py[0])) * (1 - s.frictionY);
    for (int i = 0; i < weights; i++) { s.px[i] += s.vx[i]; s.py[i] += s.vy[i]; }
    s.phase += s.waveSpeed;
    for (int i = 0; i < weights; i++) if (!(fabsf(s.px[i]) < 1e4f && fabsf(s.py[i]) < 1e4f)) s.known = false;
}

void Player::advance(float n) {
    for (auto &p : playing) {
        const Timeline &t = timelines[p.timeline]; if (p.done) { p.ratio.step(n); continue; }
        bool diff = p.flags & 2, loops = t.end > t.begin && t.begin >= 0; float last = t.last >= 0 ? t.last : t.frames;
        p.at += n; p.ratio.step(n);
        if (loops && p.at >= t.end) {
            for (size_t i = 0; i < t.tracks.size(); i++) p.first[i] = sample(t.tracks[i], t.end, p.first[i]);
            p.at = t.begin + fmodf(p.at - t.begin, t.end - t.begin);
        } else if (!loops && p.at >= last) { p.at = last; p.done = true; }
        if (!diff && p.ratio.value >= 1) for (size_t i = 0; i < t.tracks.size(); i++) {
            const Track &k = t.tracks[i]; if (!loops && p.at > k.end + n) continue;
            variables[k.variable].value = sample(k, p.at, p.first[i]); variables[k.variable].frames = 0;
        }
    }
    playing.erase(std::remove_if(playing.begin(), playing.end(), [&](const Playing &p) {
        if (p.stops && p.ratio.frames <= 0) return true;
        if (!(p.flags & 2) || !p.done || timelines[p.timeline].last < 0) return false;
        for (auto &k : timelines[p.timeline].tracks) if (k.keys.back()[1] != 0) return false;
        return true;
    }), playing.end());
    for (auto &v : variables) {
        if (v.frames > 0) {
            v.at += n;
            if (v.at >= v.frames) { v.value = v.to; v.frames = 0; }
            else { float t = ease(v.at / v.frames, v.easing); v.value = v.path >= 0 ? along(paths[v.path], v.from, v.to, t) : v.from + (v.to - v.from) * t; }
        }
        if (v.slip != 0) { v.slipAt += n; if (v.slipAt >= 15) v.slip = 0; }
        for (auto &e : v.extra) if (e.second[4] > 0) {
            auto &d = e.second; d[3] += n; if (d[3] >= d[4]) { d[0] = d[2]; d[4] = 0; } else d[0] = d[1] + (d[2] - d[1]) * ease(d[3] / d[4], d[5]);
        }
    }
    x.step(n); y.step(n); scale.step(n); rot.step(n); gray.step(n); outerRot.step(n);
    for (auto &c : color) c.step(n);
    for (auto &f : force) { f[0].step(n); f[1].step(n); }
    for (auto &b : blinks) {
        if (b.at >= 0) { b.at += n; if (b.at >= b.frames) { b.at = -1; b.wait = b.least + (b.most - b.least) * random(); } }
        else if ((b.wait -= n) <= 0) b.at = 0;
    }
    if (wind[2] != 0) {
        float way = wind[1] - wind[0], frames = std::max(30.f, fabsf(way / wind[2])); windAt += n / frames;
        if (windAt >= 1) { windAt = 0; wind[4] = wind[3] + (wind[4] - wind[3]); seed += 7; }
        float s = sinf(windAt * 3.14159265f); windPower = s * s * (wind[3] + (wind[4] - wind[3]) * .5f) * (way < 0 ? -1 : 1);
    } else windPower = 0;
    clock += n;
}

void Player::work() {                       // the numbers the layers follow, from everything that has a say in them
    now.resize(variables.size());
    for (size_t i = 0; i < variables.size(); i++) {
        Variable &v = variables[i]; float o = v.value;
        if (v.slip != 0) { float t = 1 - v.slipAt / 15; o += v.slip * t * t * (3 - 2 * t); }
        for (auto &e : v.extra) o += e.second[0];
        now[i] = o;
    }
    for (auto &p : playing) {
        const Timeline &t = timelines[p.timeline];
        if (p.flags & 2) { for (size_t i = 0; i < t.tracks.size(); i++) now[t.tracks[i].variable] += sample(t.tracks[i], p.at, p.first[i]) * p.ratio.value; }
        else if (p.ratio.value < 1) for (size_t i = 0; i < t.tracks.size(); i++) { float &o = now[t.tracks[i].variable]; o += (sample(t.tracks[i], p.at, p.first[i]) - o) * p.ratio.value; }
    }
    for (auto &s : selectors) {
        int on = (int)now[s.variable];
        for (size_t i = 0; i < s.options.size(); i++) {
            float to = (int)i == on ? s.options[i][2] : s.options[i][1], step = fabsf(s.options[i][1] - s.options[i][2]) / 12;
            s.now[i] = !s.ready || fabsf(to - s.now[i]) <= step ? to : s.now[i] + (to > s.now[i] ? step : -step); now[(int)s.options[i][0]] = s.now[i];
        }
        s.ready = true;
    }
    for (auto &b : blinks) if (b.at >= 0) {
        float &o = now[b.variable], low = std::min(b.begin, b.end), high = std::max(b.begin, b.end); if (o < low || o >= high) continue;
        float t = b.at / b.frames; t = t < .3f ? t / .3f : t < .45f ? 1 : 1 - (t - .45f) / .55f; o += (b.end - o) * std::max(0.f, std::min(1.f, t));
    }
    for (auto &c : clamps) {
        float &a = now[c.lr], &b = now[c.ud];
        if (c.round) { float u = a / (a < 0 ? -c.least : c.most), v = b / (b < 0 ? -c.least : c.most), n = sqrtf(u * u + v * v); if (n > 1) { a /= n; b /= n; } }
        else { a = std::max(c.least, std::min(c.most, a)); b = std::max(c.least, std::min(c.most, b)); }
    }
    for (auto &s : swings) if (s.known) {
        float k = swingScale[s.kind == 0 ? 0 : s.kind], wave = windPower != 0 ? sinf(s.phase) * s.wave * std::min(1.f, fabsf(windPower)) : 0;
        if (s.lr >= 0) now[s.lr] += s.px[0] * s.scaleX[0] * k;
        if (s.lrm >= 0) now[s.lrm] += (s.px[1] * s.scaleX[1] + wave) * k;
        if (s.ud >= 0) now[s.ud] += (s.py[0] - s.rest - (s.bust ? 0 : s.length[0])) * s.scaleY[0] * k;
    }
}

void Player::update(float frames) {
    if (!(frames >= 0)) frames = 0;
    if (frames > 30) frames = 30;           // after a pause the figure goes on where it was
    advance(frames); left += frames; int steps = (int)(left + .001f); left -= steps; if (left < 0) left = 0;
    for (int i = 0; i < steps; i++) for (auto &s : swings) if (s.probe >= 0) swing(s);
    work(); fresh = false;
}

void Player::settle() {
    for (auto &v : variables) { if (v.frames > 0) { v.value = v.to; v.frames = 0; } v.slip = 0; for (auto &e : v.extra) if (e.second[4] > 0) { e.second[0] = e.second[2]; e.second[4] = 0; } }
    for (auto &s : selectors) s.ready = false;
    for (auto &s : swings) s.known = false;
    for (Glide *g : {&x, &y, &scale, &rot, &gray, &outerRot, &color[0], &color[1], &color[2], &color[3]}) if (g->frames > 0) { g->value = g->to; g->frames = 0; }
    stale = true;
}

// ---------------------------------------------------------------- the pose

float Player::mapped(const Motion &m, int control, float frame) const {
    if (control < 0 || control >= (int)m.controls.size()) return frame;
    const Control &c = m.controls[control]; if (c.variable < 0) return frame;
    float v = now[c.variable]; if (c.whole) v = (float)(int)v;
    v = std::max(std::min(c.begin, c.end), std::min(std::max(c.begin, c.end), v));
    return c.begin == c.end || c.steps <= 0 ? 0 : c.steps * (v - c.begin) / (c.end - c.begin);
}

int Player::tail(const Link &l) const {     // where bending ends and only moving along begins
    int b = l.inherited; if (l.rigid) return b;
    while (b >= 0 && !benders[b].rigid) b = benders[b].parent;
    return b >= 0 ? benders[b].parent : -1;
}

void Player::visitMotion(int index, float frame, const Pose &parent, int link, int mask, int depth) {
    if (depth > 64) return;
    const Motion &m = motions[index]; frame = mapped(m, m.control, frame);
    int from = (int)parts.size(), at = (int)groups.size(); groups.resize(at + m.layers.size(), {0, 0});
    for (int l : m.roots) visitLayer(index, l, frame, parent, link, mask, at, depth);
    const std::vector<int> *front = nullptr;
    for (auto &o : m.orders) { if (o.time > frame) break; front = o.front.empty() ? nullptr : &o.front; }
    if (!front || (int)parts.size() - from < 2) return;
    order.clear();
    for (size_t i = front->size(); i--;) {
        auto g = groups[at + (*front)[i]]; size_t first = order.size(); for (int k = g.first; k < g.second; k++) order.push_back(k);
        std::sort(order.begin() + first, order.end(), [&](int a, int b) { return parts[a].rank < parts[b].rank; });
    }
    if ((int)order.size() == (int)parts.size() - from) for (size_t i = 0; i < order.size(); i++) parts[order[i]].rank = from + (int)i;
}

void Player::visitLayer(int motion, int layer, float frame, const Pose &parent, int link, int mask, int groupsAt, int depth) {
    if (depth > 200 || links.size() > 20000) return;
    const Motion &m = motions[motion]; const Layer &l = m.layers[layer]; groups[groupsAt + layer] = {(int)parts.size(), (int)parts.size()};
    float at = mapped(m, l.control, frame); int k = -1;
    { int lo = 0, hi = (int)l.keys.size(); while (lo < hi) { int mid = (lo + hi) / 2; if (l.keys[mid].time <= at) lo = mid + 1; else hi = mid; } k = lo - 1; }
    if (k < 0 || !l.keys[k].shown) { for (int c : l.children) visitLayer(motion, c, frame, parent, link, mask, groupsAt, depth + 1); return; }
    const Key &a = l.keys[k], *next = a.glides && k + 1 < (int)l.keys.size() && l.keys[k + 1].shown && l.keys[k + 1].time > a.time ? &l.keys[k + 1] : &a; const Key &b = *next;
    float f = next == &a ? 0 : std::max(0.f, std::min(1.f, (at - a.time) / (b.time - a.time)));
    auto mix = [&](float Key::*v) { return a.*v + (b.*v - a.*v) * f; };

    Pose o, me; me.sx = mix(&Key::scaleX); me.sy = mix(&Key::scaleY); me.kx = mix(&Key::slantX); me.ky = mix(&Key::slantY); me.fx = a.flipX; me.fy = a.flipY;
    { float to = b.angle; if (to - a.angle > 180) to -= 360; else if (a.angle - to > 180) to += 360; me.angle = a.angle + (to - a.angle) * f; }
    float px = mix(&Key::x), py = mix(&Key::y); o.opacity = std::max(0.f, std::min(255.f, mix(&Key::opacity))) / 255; int in = l.inherit;
    if (in & 0x400) o.opacity *= parent.opacity;
    o.x = parent.x + parent.a * px + parent.c * py; o.y = parent.y + parent.b * px + parent.d * py; o.z = parent.z + mix(&Key::z);
    bool whole = (in & 0x1FC) == 0x1FC, plain = me.angle == 0 && me.sx == 1 && me.sy == 1 && me.kx == 0 && me.ky == 0 && !me.fx && !me.fy;
    o.fx = me.fx ^ (in & 4 && parent.fx); o.fy = me.fy ^ (in & 8 && parent.fy); o.angle = me.angle + (in & 16 ? parent.angle : 0);
    o.sx = me.sx * (in & 32 ? parent.sx : 1); o.sy = me.sy * (in & 64 ? parent.sy : 1); o.kx = me.kx + (in & 128 ? parent.kx : 0); o.ky = me.ky + (in & 256 ? parent.ky : 0);
    if (whole && plain) { o.a = parent.a; o.b = parent.b; o.c = parent.c; o.d = parent.d; }
    else {
        const Pose &use = whole ? me : o; float A = 1, B = 0, C = 0, D = 1;
        for (int op : l.order) {
            float p = A, q = B, r = C, s = D;
            if (op == 0) { if (use.fx) { A = -A; C = -C; } if (use.fy) { B = -B; D = -D; } }
            else if (op == 1 && use.angle != 0) { float t = use.angle * 0.0174532925f, co = cosf(t), si = sinf(t); A = co * p - si * q; B = si * p + co * q; C = co * r - si * s; D = si * r + co * s; }
            else if (op == 2) { A = p * use.sx; B = q * use.sy; C = r * use.sx; D = s * use.sy; }
            else if (op == 3) { A = p + use.kx * q; B = q + use.ky * p; C = r + use.kx * s; D = s + use.ky * r; }
        }
        if (whole) { o.a = parent.a * A + parent.c * B; o.b = parent.b * A + parent.d * B; o.c = parent.a * C + parent.c * D; o.d = parent.b * C + parent.d * D; }
        else { o.a = A; o.b = B; o.c = C; o.d = D; }
    }
    const Pose under = in & 0x400000 ? parent : o;

    int my = (int)links.size();
    { Link n; n.parent = link; n.inherited = link >= 0 ? links[link].chain() : -1; n.combine = l.combine; n.rigid = n.inherited >= 0 && !(in & 0x2000000); links.push_back(n); }
    int inner = mask;
    if (l.type == 0 || l.type == 12) sprite(l, a, b, f, o, my, mask);
    if (l.type == 12 && l.stencil & 3) {
        inner = (int)masks.size(); masks.push_back({mask, l.stencil, motion, groupsAt, &l, -1});
        if (!shapes.empty() && shapes.back().rank == my) masks[inner].own = (int)shapes.size() - 1;
    }
    if (l.type == 3 && a.source == Motion_) {
        const Motion &c = motions[a.index]; float start = a.start;
        if (c.loop >= 0 && c.last > c.loop) { start += clock; if (start > c.last) start = c.loop + fmodf(start - c.loop, c.last - c.loop); }
        visitMotion(a.index, start, under, my, mask, depth + 1);
    }
    if (links[my].bender < 0 && links[my].rigid) {
        Bender n; n.parent = links[my].inherited; n.active = false; n.rigid = true; links[my].bender = (int)benders.size(); benders.push_back(n);
    }
    groups[groupsAt + layer].second = (int)parts.size();
    if (l.probe >= 0) { float ax = o.x, ay = o.y; bend(my, ax, ay, o.x, o.y, true); probed[l.probe] = {ax, ay, 1}; }
    for (int c : l.children) visitLayer(motion, c, frame, under, my, inner, groupsAt, depth + 1);
}

void Player::bend(int link, float &px, float &py, float ax, float ay, bool moved) {
    const Link &l = links[link]; int end = tail(l);
    for (int b = l.inherited; b >= 0 && b != end; b = benders[b].parent) if (benders[b].active) warp(benders[b], px, py);
    if (end < 0) return;
    float sx = ax, sy = ay; for (int b = l.inherited; b >= 0 && b != end; b = benders[b].parent) if (benders[b].active) warp(benders[b], sx, sy);
    float tx = sx, ty = sy; for (int b = end; b >= 0; b = benders[b].parent) if (benders[b].active) warp(benders[b], tx, ty);
    px += tx - sx; py += ty - sy;
}

void Player::sprite(const Layer &l, const Key &a, const Key &b, float f, const Pose &o, int link, int mask) {
    if (a.source != Blank && a.source != Image) return;
    float patch[32]; bool bent = a.bend >= 0 || b.bend >= 0;
    if (bent) { const float *p = a.bend >= 0 ? &bends[a.bend] : FLAT, *q = b.bend >= 0 ? &bends[b.bend] : FLAT; for (int i = 0; i < 32; i++) patch[i] = p[i] + (q[i] - p[i]) * f; }
    auto flat = [](const float *p) { for (int i = 0; i < 32; i++) if (fabsf(p[i] - FLAT[i]) > 1e-5f) return false; return true; };
    Box box; const Picture *pic = nullptr;
    if (a.source == Blank) { if (!bent) return; box = {a.blank[0], a.blank[1], a.blank[2], a.blank[3]}; }
    else { pic = &pictures[a.index]; if (!(pic->width > 0 && pic->height > 0)) return; box = {pic->width, pic->height, pic->x, pic->y}; }
    box.x += a.offsetX + (b.offsetX - a.offsetX) * f; box.y += a.offsetY + (b.offsetY - a.offsetY) * f;
    if (o.opacity <= 0) return;

    bool crooked = bent && l.bends && !flat(patch);
    if (bent && l.bends && l.sync & 9) {    // what lies on this layer bends along with it
        Link &me = links[link]; int had = me.inherited; float placed[32]; memcpy(placed, patch, sizeof placed);
        if (l.combine) for (int p = me.parent; p >= 0; p = links[p].parent) {
            const Link &up = links[p];
            if (up.active) { if (me.inherited >= 0 && me.inherited == up.bender) me.inherited = benders[me.inherited].parent; for (int i = 0; i < 32; i++) placed[i] += own[up.own][i] - FLAT[i]; }
            if (!up.combine) break;
        }
        float det = o.a * o.d - o.b * o.c;
        if (flat(placed) || fabsf(det) < 1e-12f) me.inherited = had;
        else {
            me.active = true; me.own = (int)own.size(); own.emplace_back(); memcpy(own.back().data(), patch, sizeof patch); memcpy(patch, placed, sizeof patch); crooked = true;
            Bender n; n.ia = o.d / det; n.ib = -o.c / det; n.ic = -o.b / det; n.id = o.a / det; n.x = o.x; n.y = o.y; n.box = box; n.parent = me.inherited; n.active = true; n.rigid = me.rigid || !(l.sync & 8);
            for (int i = 0; i < 16; i++) { float u = placed[i * 2] * box.w - box.x, v = placed[i * 2 + 1] * box.h - box.y; n.p[i * 2] = o.x + o.a * u + o.c * v; n.p[i * 2 + 1] = o.y + o.b * u + o.d * v; }
            me.bender = (int)benders.size(); benders.push_back(n);
        }
    }
    if (!pic) return;

    const Link &me = links[link]; int cells = 1;
    if (crooked || me.inherited >= 0) {     // fine enough for its size on the screen, not finer: this is what slow phones pay for
        float longest = std::max(box.w * sqrtf(o.a * o.a + o.b * o.b), box.h * sqrtf(o.c * o.c + o.d * o.d));
        cells = longest <= 100 ? 3 : longest <= 220 ? 4 : longest <= 500 ? 6 : longest <= 900 ? 8 : 10;
        cells = std::max(2, std::min(20, (int)lrintf(cells * std::max(.25f, std::min(2.f, division)))));
    }
    int side = cells + 1, first = (int)points.size() / 2; Part part; const Texture &t = textures[pic->texture];
    part.texture = pic->texture; part.blend = a.blend; part.mask = mask; part.first = first; part.count = side * side; part.index = (int)index.size(); part.indices = cells * cells * 6;
    part.z = o.z; part.l = part.t = 1e9f; part.r = part.b = -1e9f; part.rank = (int)parts.size();
    points.resize(points.size() + part.count * 2); uv.resize(points.size()); float *p = &points[first * 2], *q = &uv[first * 2];

    int end = tail(me); float mx = 0, my = 0;
    if (end >= 0) {
        float sx = o.x, sy = o.y; for (int k = me.inherited; k >= 0 && k != end; k = benders[k].parent) if (benders[k].active) warp(benders[k], sx, sy);
        float tx = sx, ty = sy; for (int k = end; k >= 0; k = benders[k].parent) if (benders[k].active) warp(benders[k], tx, ty);
        mx = tx - sx; my = ty - sy;
    }
    for (int r = 0; r < side; r++) for (int c = 0; c < side; c++, p += 2, q += 2) {
        float u = (float)c / cells, v = (float)r / cells, x = u, y = v; if (crooked) surface(patch, u, v, x, y);
        x = x * box.w - box.x; y = y * box.h - box.y; float wx = o.x + o.a * x + o.c * y, wy = o.y + o.b * x + o.d * y;
        for (int k = me.inherited; k >= 0 && k != end; k = benders[k].parent) if (benders[k].active) warp(benders[k], wx, wy);
        p[0] = wx + mx; p[1] = wy + my; q[0] = (pic->left + u * pic->width) / t.width; q[1] = 1 - (pic->top + v * pic->height) / t.height;
        part.l = std::min(part.l, p[0]); part.r = std::max(part.r, p[0]); part.t = std::min(part.t, p[1]); part.b = std::max(part.b, p[1]);
    }
    for (int r = 0; r < cells; r++) for (int c = 0; c < cells; c++) { int i = r * side + c; int s[6] = {i, i + side, i + 1, i + 1, i + side, i + side + 1}; index.insert(index.end(), s, s + 6); }
    uint32_t ca = a.color, cb = b.color; float neutral = a.blend & 16 ? 1 : 2; uint32_t rgba = 0;
    for (int i = 0; i < 4; i++) {
        int shift = 24 - i * 8;     // stored as red, green, blue (80 = unchanged), alpha (FF = solid)
        float own = (ca >> shift & 255) + ((float)(cb >> shift & 255) - (ca >> shift & 255)) * f;
        float v = i < 3 ? own / 128 * color[i].value * neutral : own / 255 * color[3].value * o.opacity;
        rgba |= (uint32_t)lrintf(std::max(0.f, std::min(1.f, v)) * 255) << 8 * i;
    }
    tint.resize(points.size() / 2, rgba);
    if (l.type == 12) { part.rank = link; shapes.push_back(part); } else parts.push_back(part);
}

// ---------------------------------------------------------------- the list of commands

void Player::mesh(const int *which, int n, const std::vector<Part> &from) {
    int count = 0, indices = 0; for (int i = 0; i < n; i++) { count += from[which[i]].count; indices += from[which[i]].indices; }
    size_t at = out.size(); out.resize(at + 6 + count * 6 + indices); uint32_t *o = &out[at];
    o[0] = 10; o[1] = (uint32_t)(4 + count * 6 + indices) * 4; o[2] = 3; o[3] = 0; o[4] = count; o[5] = indices;
    float *v = (float *)(o + 6), *t = v + count * 3; uint32_t *c = o + 6 + count * 5, *k = c + count;
    float s = scale.value * size(), co = cosf(rot.value) * s, si = sinf(rot.value) * s; int first = 0;
    for (int i = 0; i < n; i++) {
        const Part &p = from[which[i]]; const float *q = &points[p.first * 2];
        for (int j = 0; j < p.count; j++, v += 3, q += 2) { v[0] = x.value + co * q[0] - si * q[1]; v[1] = y.value + si * q[0] + co * q[1]; v[2] = 0; }
        memcpy(t, &uv[p.first * 2], p.count * 8); t += p.count * 2; memcpy(c, &tint[p.first], p.count * 4); c += p.count;
        for (int j = 0; j < p.indices; j++) *k++ = first + index[p.index + j];
        first += p.count;
    }
}

void Player::draw() {
    std::vector<float> look(now); for (const Glide *g : {&x, &y, &scale, &rot, &gray, &color[0], &color[1], &color[2], &color[3]}) look.push_back(g->value);
    look.push_back(division); look.push_back(original);
    bool lively = false; for (auto &m : motions) if (m.loop >= 0 && m.last > m.loop) { lively = true; break; }
    if (!stale && !lively && look == drawn) return;     // nothing moved: the last list still holds
    drawn.swap(look); stale = false;
    benders.clear(); links.clear(); own.clear(); parts.clear(); shapes.clear(); masks.clear(); groups.clear(); points.clear(); uv.clear(); tint.clear(); index.clear(); out.clear();
    if (base >= 0) visitMotion(base, 0, Pose(), -1, -1, 0);
    sorted.resize(parts.size()); for (size_t i = 0; i < parts.size(); i++) sorted[i] = (int)i;
    std::sort(sorted.begin(), sorted.end(), [&](int a, int b) { return parts[a].z != parts[b].z ? parts[a].z < parts[b].z : parts[a].rank != parts[b].rank ? parts[a].rank < parts[b].rank : a < b; });

    float s = scale.value * size(), co = cosf(rot.value) * s, si = sinf(rot.value) * s;
    auto area = [&](uint32_t type, float l, float t, float r, float b) {
        float X[4] = {l, r, l, r}, Y[4] = {t, t, b, b}, m[4] = {1e9f, 1e9f, -1e9f, -1e9f};
        for (int i = 0; i < 4; i++) { float px = x.value + co * X[i] - si * Y[i], py = y.value + si * X[i] + co * Y[i]; m[0] = std::min(m[0], px); m[1] = std::min(m[1], py); m[2] = std::max(m[2], px); m[3] = std::max(m[3], py); }
        command(type, {raw(m[0]), raw(m[1]), raw(m[2]), raw(m[3])});
    };
    command(1, {0}); command(13, {gray.value > 0 ? 5u : 0u, (uint32_t)lrintf(std::max(0.f, std::min(1.f, gray.value)) * 255)});
    int texture = -1, blend = -1, mask = -1; std::vector<int> chain, shape;
    auto flush = [&](const int *which, int n, const std::vector<Part> &from) {      // one picture, one blend mode: one mesh
        for (int i = 0; i < n;) {
            const Part &p = from[which[i]]; bool alone = (p.blend & 0xF00) == 0x100; int e = i + 1, count = p.count;
            while (!alone && e < n && from[which[e]].texture == p.texture && from[which[e]].blend == p.blend && count + from[which[e]].count < 60000) count += from[which[e++]].count;
            if (p.texture != texture) command(4, {(uint32_t)(texture = p.texture)});
            if (p.blend != blend) command(3, {(uint32_t)(blend = p.blend)});
            if (alone) { if (p.blend & 0xF) command(15, {raw(0)}); area(14, p.l, p.t, p.r, p.b); }
            mesh(which + i, e - i, from); i = e;
        }
    };
    for (size_t i = 0; i < sorted.size();) {
        size_t e = i + 1; int want = parts[sorted[i]].mask; while (e < sorted.size() && parts[sorted[e]].mask == want) e++;
        bool seen = true;
        if (want != mask) {
            if (mask >= 0) command(9, {});
            mask = -1;
            if (want >= 0) {
                chain.clear(); bool outer = false; for (int m = want; m >= 0; m = masks[m].parent) { chain.push_back(m); outer |= (masks[m].stencil & 3) == 2; }
                std::reverse(chain.begin(), chain.end()); int level = outer ? 1 : 0;
                auto forms = [&](const Mask &m) { shape.clear(); for (int k : m.layer->masks) for (int j = groups[m.groups + k].first; j < groups[m.groups + k].second; j++) shape.push_back(j); };
                for (int c : chain) { forms(masks[c]); if ((masks[c].stencil & 3) == 1 && shape.empty() && masks[c].own < 0) seen = false; }
                if (seen) {
                    float l = 1e9f, t = 1e9f, r = -1e9f, b = -1e9f; for (size_t k = i; k < e; k++) { const Part &p = parts[sorted[k]]; l = std::min(l, p.l); t = std::min(t, p.t); r = std::max(r, p.r); b = std::max(b, p.b); }
                    area(11, l, t, r, b); command(5, {(uint32_t)level});
                    for (int c : chain) {
                        const Mask &m = masks[c]; bool in = (m.stencil & 3) == 1; command(in ? 6 : 7, {(uint32_t)level}); forms(m);
                        if (!shape.empty()) flush(shape.data(), (int)shape.size(), parts);
                        if (m.own >= 0) flush(&m.own, 1, shapes);
                        if (in) level++;
                    }
                    command(8, {(uint32_t)level}); command(12, {}); mask = want;
                }
            }
        }
        if (seen) flush(&sorted[i], (int)(e - i), parts);
        i = e;
    }
    if (mask >= 0) command(9, {});
    command(2, {});
}

int devices = 0;
Player *of(intptr_t id) { return (Player *)id; }

}  // namespace

// ---------------------------------------------------------------- the functions the games call

#define API extern "C" __attribute__((visibility("default")))
#define PLAYER(otherwise) Player *p = of(id); if (!p) return otherwise

API const char *Native_Emote_GetSDKVersion() { return "Unidroid"; }
API const char *Native_Emote_GetBuildDateTime() { return ""; }
API int Native_Emote_CheckValidObject(const uint8_t *data, int size) { Psb f; return data && size > 0 && f.open(data, size) ? 1 : 0; }
API int Native_Emote_GetExternalTextureCount(const uint8_t *data, int size) {
    Psb f; if (!data || size <= 0 || !f.open(data, size)) return 0;
    int n = 0; const Value &s = f.root["source"]; if (s.fields) for (auto &e : *s.fields) if (e.second["texture"].kind == Value::Object && !e.second["texture"]["pixel"]) n++;
    return n;
}

API int Native_EmoteDevice_Require() { return devices++ ? 1 : 0; }
API int Native_EmoteDevice_Release() { if (devices) devices--; return devices; }
API int Native_EmoteDevice_RefCount() { return devices; }
API int Native_EmoteDevice_Initialize() { return 1; }
API int Native_EmoteDevice_Finish() { return 1; }
API int Native_EmoteDevice_SetInitializeParams(int) { return 1; }
API float Native_EmoteDevice_GetMainMemUsage() { return 0; }
API int Native_EmoteDevice_GetMainMemTotalSize() { return 64 << 20; }
API int Native_EmoteDevice_GetMainMemAllocatedSize() { return 0; }
API int Native_EmoteDevice_SetForceBufferedBlend(int) { return 1; }
API int Native_EmoteDevice_SetMaskRegionClipping(int) { return 1; }
API int Native_EmoteDevice_SetProtectTranslucentTextureColor(int) { return 1; }
API int Native_EmoteDevice_SetGpuMeshDeformationEnabled(int) { return 1; }

API intptr_t Native_EmotePlayer_Initialize(const Ref *files, int n) {
    std::unique_ptr<Player> p(new Player); return files && n > 0 && p->open(files, n) ? (intptr_t)p.release() : 0;
}
API intptr_t Native_EmotePlayer_InitializeAsync(const Ref *files, int n) { return Native_EmotePlayer_Initialize(files, n); }
API int Native_EmotePlayer_IsInitializeCompleted(intptr_t) { return 1; }
API int Native_EmotePlayer_Finish(intptr_t id) { delete of(id); return 1; }

API int Native_EmotePlayer_SetScreenSize(intptr_t, int, int) { return 1; }
API int Native_EmotePlayer_SetPixelScale(intptr_t) { return 1; }
API int Native_EmotePlayer_SetAsOriginalScale(intptr_t id, int on) { PLAYER(0); p->original = on & 255; return 1; }
API int Native_EmotePlayer_SetCoord(intptr_t id, float x, float y, float n, float e) { PLAYER(0); p->x.set(x, n, e); p->y.set(y, n, e); return 1; }
API int Native_EmotePlayer_SetScale(intptr_t id, float v, float n, float e) { PLAYER(0); p->scale.set(v, n, e); return 1; }
API int Native_EmotePlayer_SetRot(intptr_t id, float v, float n, float e) { PLAYER(0); p->rot.set(v, n, e); return 1; }
API int Native_EmotePlayer_SetColor(intptr_t id, float r, float g, float b, float a, float n, float e) { PLAYER(0); float v[4] = {r, g, b, a}; for (int i = 0; i < 4; i++) p->color[i].set(v[i], n, e); return 1; }
API int Native_EmotePlayer_SetGrayscale(intptr_t id, float v, float n, float e) { PLAYER(0); p->gray.set(v, n, e); return 1; }
API int Native_EmotePlayer_SetMeshDivisionRatio(intptr_t id, float v) { PLAYER(0); p->division = v; return 1; }
API int Native_EmotePlayer_SetBustScale(intptr_t id, float v) { PLAYER(0); p->swingScale[0] = v; return 1; }
API int Native_EmotePlayer_SetHairScale(intptr_t id, float v) { PLAYER(0); p->swingScale[1] = v; return 1; }
API int Native_EmotePlayer_SetPartsScale(intptr_t id, float v) { PLAYER(0); p->swingScale[2] = v; return 1; }
API int Native_EmotePlayer_SetCommandBufferOutputPrimitive(intptr_t, int) { return 1; }
API int Native_EmotePlayer_SetStereovisionEnabled(intptr_t, int) { return 1; }
API int Native_EmotePlayer_SetStereovisionVolume(intptr_t, float) { return 1; }
API int Native_EmotePlayer_SetStereovisionParallaxRatio(intptr_t, float) { return 1; }
API int Native_EmotePlayer_SetStereovisionRenderScreen(intptr_t, int) { return 1; }
API int Native_EmotePlayer_SetOuterForce(intptr_t id, const char *what, float x, float y, float n, float e) {
    PLAYER(0); if (!what) return 0; int k = !strcmp(what, "bust") ? 0 : !strcmp(what, "hair") ? 1 : !strcmp(what, "parts") ? 2 : -1; if (k < 0) return 0;
    p->force[k][0].set(x, n, e); p->force[k][1].set(y, n, e); return 1;
}
API int Native_EmotePlayer_SetOuterRot(intptr_t id, float v, float n, float e) { PLAYER(0); p->outerRot.set(v, n, e); return 1; }
API int Native_EmotePlayer_StartWind(intptr_t id, float start, float goal, float speed, float least, float most) {
    PLAYER(0); float v[5] = {start, goal, speed, least, most}; if (memcmp(v, p->wind, sizeof v)) { memcpy(p->wind, v, sizeof v); p->windAt = 0; } return 1;
}
API int Native_EmotePlayer_StopWind(intptr_t id) { PLAYER(0); p->wind[2] = 0; return 1; }

API int Native_EmotePlayer_SetVariable(intptr_t id, const char *label, float v, float n, float e) { PLAYER(0); if (!label || !*label) return 0; p->set(p->variable(label), v, n, e); return 1; }
API float Native_EmotePlayer_GetVariable(intptr_t id, const char *label) { PLAYER(0); if (!label) return 0; auto f = p->variableByName.find(label); return f == p->variableByName.end() ? 0 : p->variables[f->second].value; }
API int Native_EmotePlayer_SetVariableDiff(intptr_t id, const char *module, const char *label, float v, float n, float e) {
    PLAYER(0); if (!label || !*label) return 0; auto &d = p->variables[p->variable(label)].extra[module ? module : ""];
    if (n > 0) { d[1] = d[0]; d[2] = v; d[3] = 0; d[4] = n; d[5] = e; } else { d[0] = d[2] = v; d[4] = 0; } return 1;
}
API float Native_EmotePlayer_GetVariableDiff(intptr_t id, const char *module, const char *label) {
    PLAYER(0); if (!label) return 0; auto f = p->variableByName.find(label); if (f == p->variableByName.end()) return 0;
    auto &x = p->variables[f->second].extra; auto g = x.find(module ? module : ""); return g == x.end() ? 0 : g->second[0];
}
API int Native_EmotePlayer_CountVariables(intptr_t id) { PLAYER(0); return (int)p->listed.size(); }
API const char *Native_EmotePlayer_GetVariableLabelAt(intptr_t id, int i) { PLAYER(""); return i >= 0 && i < (int)p->listed.size() ? p->listed[i].label.c_str() : ""; }
API int Native_EmotePlayer_CountVariableFrameAt(intptr_t id, int i) { PLAYER(0); return i >= 0 && i < (int)p->listed.size() ? (int)p->listed[i].frames.size() : 0; }
API const char *Native_EmotePlayer_GetVariableFrameLabelAt(intptr_t id, int i, int k) { PLAYER(""); return i >= 0 && i < (int)p->listed.size() && k >= 0 && k < (int)p->listed[i].frames.size() ? p->listed[i].frames[k].second.c_str() : ""; }
API float Native_EmotePlayer_GetVariableFrameValueAt(intptr_t id, int i, int k) { PLAYER(0); return i >= 0 && i < (int)p->listed.size() && k >= 0 && k < (int)p->listed[i].frames.size() ? p->listed[i].frames[k].first : 0; }

API int Native_EmotePlayer_CountMainTimelines(intptr_t id) { PLAYER(0); return (int)p->mains.size(); }
API const char *Native_EmotePlayer_GetMainTimelineLabelAt(intptr_t id, int i) { PLAYER(""); return i >= 0 && i < (int)p->mains.size() ? p->timelines[p->mains[i]].label.c_str() : ""; }
API int Native_EmotePlayer_CountDiffTimelines(intptr_t id) { PLAYER(0); return (int)p->diffs.size(); }
API const char *Native_EmotePlayer_GetDiffTimelineLabelAt(intptr_t id, int i) { PLAYER(""); return i >= 0 && i < (int)p->diffs.size() ? p->timelines[p->diffs[i]].label.c_str() : ""; }
API int Native_EmotePlayer_PlayTimeline(intptr_t id, const char *label, int flags) { PLAYER(0); int t = p->timeline(label); if (t < 0) return 0; p->play(t, flags); return 1; }
API int Native_EmotePlayer_StopTimeline(intptr_t id, const char *label) { PLAYER(0); int t = p->timeline(label); if (t >= 0) p->stop(t); else if (!label || !*label) p->playing.clear(); return 1; }
API int Native_EmotePlayer_IsTimelinePlaying(intptr_t id, const char *label) { PLAYER(0); int t = p->timeline(label); Playing *q = t < 0 ? nullptr : p->find(t); return q && !q->done; }
API int Native_EmotePlayer_IsLoopTimeline(intptr_t id, const char *label) { PLAYER(0); int t = p->timeline(label); return t >= 0 && p->timelines[t].begin >= 0 && p->timelines[t].end > p->timelines[t].begin; }
API float Native_EmotePlayer_GetTimelineTotalFrameCount(intptr_t id, const char *label) { PLAYER(0); int t = p->timeline(label); return t < 0 ? 0 : p->timelines[t].last >= 0 ? p->timelines[t].last : p->timelines[t].frames; }
API int Native_EmotePlayer_CountPlayingTimelines(intptr_t id) { PLAYER(0); return (int)p->playing.size(); }
API const char *Native_EmotePlayer_GetPlayingTimelineLabelAt(intptr_t id, int i) { PLAYER(""); return i >= 0 && i < (int)p->playing.size() ? p->timelines[p->playing[i].timeline].label.c_str() : ""; }
API int Native_EmotePlayer_GetPlayingTimelineFlagsAt(intptr_t id, int i) { PLAYER(0); return i >= 0 && i < (int)p->playing.size() ? p->playing[i].flags : 0; }
API int Native_EmotePlayer_SetTimelineBlendRatio(intptr_t id, const char *label, float v, float n, float e, int stops) {
    PLAYER(0); int t = p->timeline(label); Playing *q = t < 0 ? nullptr : p->find(t); if (!q) return 0; q->ratio.set(v, n, e); q->stops = stops & 255; return 1;
}
API float Native_EmotePlayer_GetTimelineBlendRatio(intptr_t id, const char *label) { PLAYER(0); int t = p->timeline(label); Playing *q = t < 0 ? nullptr : p->find(t); return q ? q->ratio.value : 0; }
API int Native_EmotePlayer_FadeInTimeline(intptr_t id, const char *label, float n, float e) {
    PLAYER(0); int t = p->timeline(label); if (t < 0) return 0; if (!p->find(t)) { p->play(t, p->timelines[t].diff ? 3 : 1); p->find(t)->ratio = Glide(0); }
    Playing *q = p->find(t); q->ratio.set(1, n, e); q->stops = false; return 1;
}
API int Native_EmotePlayer_FadeOutTimeline(intptr_t id, const char *label, float n, float e) { return Native_EmotePlayer_SetTimelineBlendRatio(id, label, 0, n, e, 1); }

API int Native_EmotePlayer_Update(intptr_t id, float seconds) { PLAYER(0); p->update(seconds * 60); return 1; }
API int Native_EmotePlayer_IsAnimating(intptr_t id) { PLAYER(0); return p->moving(); }
API int Native_EmotePlayer_Skip(intptr_t id) { PLAYER(0); p->settle(); return 1; }
API int Native_EmotePlayer_Pass(intptr_t id) { PLAYER(0); p->settle(); return 1; }
API int Native_EmotePlayer_Step(intptr_t id) { PLAYER(0); p->settle(); return 1; }

API int Native_EmotePlayer_IsCharaProfileAvailable(intptr_t id) {
    PLAYER(0); int n = 0; for (auto &m : p->profile) for (const char *k : {"top", "bottom", "boundsLeft", "boundsTop", "boundsRight", "boundsBottom"}) if (m.first == k) n++;
    return p->height > 0 && n == 6;
}
API float Native_EmotePlayer_GetCharaHeight(intptr_t id) { PLAYER(0); return p->height; }
API int Native_EmotePlayer_CountCharaProfiles(intptr_t id) { PLAYER(0); return (int)p->profile.size(); }
API const char *Native_EmotePlayer_GetCharaProfileLabelAt(intptr_t id, int i) { PLAYER(""); return i >= 0 && i < (int)p->profile.size() ? p->profile[i].first.c_str() : ""; }
API float Native_EmotePlayer_GetCharaProfile(intptr_t id, const char *label) { PLAYER(0); if (label) for (auto &m : p->profile) if (m.first == label) return m.second * p->size(); return 0; }
API int Native_EmotePlayer_GetSuitableClearColor(intptr_t id) { PLAYER(0); return (int)p->clearColor; }

API int Native_EmotePlayer_Draw(intptr_t id) { PLAYER(0); p->draw(); return 1; }
API int Native_EmotePlayer_GetCommandBufferLength(intptr_t id) { PLAYER(0); return (int)p->out.size(); }
API const void *Native_EmotePlayer_GetCommandBuffer(intptr_t id) { PLAYER(nullptr); return p->out.empty() ? nullptr : p->out.data(); }

struct ImageInfo { int builtin, width, height, format, ast; };
API int Native_EmotePlayer_GetCommandBufferMaxImageCount(intptr_t id) { PLAYER(0); return (int)p->textures.size(); }
API int Native_EmotePlayer_GetCommandBufferBuiltinImageCount(intptr_t id) { PLAYER(0); int n = 0; for (auto &t : p->textures) n += t.pixel.kind == Value::Chunk; return n; }
API int Native_EmotePlayer_GetCommandBufferBuiltinImageInfo(intptr_t id, int i, ImageInfo *o) {
    PLAYER(0); if (!o || i < 0 || i >= (int)p->textures.size()) return 0; const Texture &t = p->textures[i];
    *o = {t.pixel.kind == Value::Chunk, (int)t.width, (int)t.height, 0, t.ast}; return 1;
}
// Pictures inside the file, as red, green, blue, alpha from the lowest row up, the way Unity keeps them.
API int Native_EmotePlayer_ExtractCommandBufferBuiltinImage(intptr_t id, int i, uint8_t *to, int) {
    PLAYER(0); if (!to || i < 0 || i >= (int)p->textures.size()) return 0; const Texture &t = p->textures[i];
    size_t n, w = (size_t)t.width, h = (size_t)t.height; const uint8_t *from = t.file ? t.file->chunk(t.pixel, n) : nullptr; memset(to, 0, w * h * 4); if (!from) return 0;
    Bytes plain; bool wide = t.type == "RGBA8" || t.type.empty();
    if (wide && n < w * h * 4) {            // runs of equal points, as the oldest files have them
        for (size_t k = 0; k < n && plain.size() < w * h * 4;) {
            int c = from[k++], m = (c & 127) + (c & 128 ? 3 : 1);
            if (c & 128) { if (k + 4 > n) break; for (; m--;) plain.insert(plain.end(), from + k, from + k + 4); k += 4; }
            else { if (k + m * 4 > n) break; plain.insert(plain.end(), from + k, from + k + m * 4); k += m * 4; }
        }
        plain.resize(w * h * 4); from = plain.data(); n = plain.size();
    }
    bool half = t.type == "RGBA4444"; if (!wide && !(half && n >= w * h * 2)) return 0;
    for (size_t r = 0; r < h; r++) {
        uint8_t *o = to + (h - 1 - r) * w * 4;
        for (size_t c = 0; c < w; c++, o += 4) {
            if (half) { unsigned v = from[(r * w + c) * 2] | from[(r * w + c) * 2 + 1] << 8; o[0] = (v >> 8 & 15) * 17; o[1] = (v >> 4 & 15) * 17; o[2] = (v & 15) * 17; o[3] = (v >> 12) * 17; continue; }
            const uint8_t *q = from + (r * w + c) * 4; o[0] = q[t.blueFirst ? 2 : 0]; o[1] = q[1]; o[2] = q[t.blueFirst ? 0 : 2]; o[3] = q[3];
        }
    }
    return 1;
}
API int Native_EmotePlayer_DestroyCommandBufferBuiltinImage(intptr_t, int) { return 1; }

API int Native_EmotePlayer_StartRecordAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_StopRecordAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_IsRecordingAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_StartReplayAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_StopReplayAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_IsReplayingAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_ClearAPILog(intptr_t) { return 0; }
API int Native_EmotePlayer_SetAPILog(intptr_t, const char *) { return 0; }
API const char *Native_EmotePlayer_GetAPILog(intptr_t) { return ""; }
