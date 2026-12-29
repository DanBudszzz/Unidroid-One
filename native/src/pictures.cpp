// Low-end mode: makes a game's pictures small in the moment the engine hands them to the graphics chip.
//
// PC games keep their pictures as plain 32-bit pixels or in formats most phones can't read, which the engine unpacks to plain
// pixels. A full-screen picture then takes 8 MB there, a novel's worth of them half a gigabyte. Every phone chip reads ETC2
// (it is part of OpenGL ES 3.0), at a quarter to an eighth of that. The engine asks for its graphics functions by name; this
// file answers for a few of them, packs each picture on all cores (etcpak) and hands the small one on. The game, its files
// and the engine know nothing of it, so it works for a game nobody has tried, and nothing has to be converted again.
//
// Games also make surfaces to draw into, often far more than they use (one keeps 534 ready). Such a surface takes its room
// here only when something is drawn into it or looked up in it.
//
// It also looks at a tiny copy of what is on the screen a few times a second: whether anything moves (then the engine may
// rest, see PcLow.cs), and whether the picture is black, white or the pink of a broken effect.
#include <atomic>
#include <algorithm>
#include <condition_variable>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <map>
#include <mutex>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <sys/mman.h>
#include <thread>
#include <time.h>
#include <unistd.h>
#include <vector>
#include "ProcessRGB.hpp"
#include "Decode.hpp"
#include "Tables.hpp"

namespace {
typedef unsigned Enum;
enum : Enum { TEXTURE_2D = 0x0DE1, TEXTURE_BINDING = 0x8069, UNSIGNED_BYTE = 0x1401, RED = 0x1903, RGB = 0x1907, RGBA = 0x1908, R8 = 0x8229, RGB8 = 0x8051, RGBA8 = 0x8058, SRGB8 = 0x8C41, SRGBA8 = 0x8C43,
    ETC_RGB = 0x9274, ETC_SRGB = 0x9275, ETC_RGBA = 0x9278, ETC_SRGBA = 0x9279, EAC_R = 0x9270, MAX_LEVEL = 0x813D, UNPACK_BUFFER = 0x88EF, UNPACK_ALIGNMENT = 0x0CF5, UNPACK_ROW_LENGTH = 0x0CF2 };

/** What the bridge and the app read; PcLow.cs knows the order. */
struct Board { int size, level, swaps, still, dark, white, pink, plain, small, kept, looks, pace, refused, wish, can; } board = { sizeof(Board) / 4 };

double now() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

// ---- many hands ---------------------------------------------------------------------------------------------------------

/** Splits work into rows; the caller works along, so that it is never slower than alone. */
struct Hands {
    std::mutex m; std::condition_variable go, over; void (*work)(void *, int) = 0; void *with = 0; std::atomic<int> next{0}; int rows = 0, busy = 0; unsigned turn = 0; bool there = false;
    void open() {
        there = true; int n = std::min(3, (int)std::thread::hardware_concurrency() - 1);
        for (int i = 0; i < n; i++) std::thread([this] {
            unsigned seen = 0; std::unique_lock<std::mutex> l(m);
            for (;;) { go.wait(l, [&] { return turn != seen; }); seen = turn; if (!work) continue; busy++; l.unlock(); for (int r; (r = next++) < rows;) work(with, r); l.lock(); if (!--busy) over.notify_one(); }
        }).detach();
    }
    void run(int n, void (*f)(void *, int), void *w) {
        if (!there) open();
        { std::lock_guard<std::mutex> l(m); work = f; with = w; rows = n; next = 0; turn++; } if (n > 1) go.notify_all();
        for (int r; (r = next++) < n;) f(w, r);
        std::unique_lock<std::mutex> l(m); over.wait(l, [&] { return !busy; }); work = 0;
    }
} hands;

// ---- packing --------------------------------------------------------------------------------------------------------------

struct Job { const uint8_t *from; int w, h, bytes, stride, blocks, high; bool alpha, half; uint64_t *to; std::atomic<long> miss{0}; std::atomic<int> looked{0}; };

inline uint32_t pixel(const Job &j, int x, int y) {
    const uint8_t *p = j.from + (size_t)y * j.stride + (size_t)x * j.bytes;
    // etcpak wants blue first; one channel goes in as all of them
    if (j.bytes == 4) return p[2] | p[1] << 8 | p[0] << 16 | (uint32_t)p[3] << 24;
    if (j.bytes == 3) return p[2] | p[1] << 8 | p[0] << 16 | 0xFF000000u;
    return p[0] * 0x01010101u;
}

inline int clamp(int v, int most) { return v < 0 ? 0 : v > most ? most : v; }

/**
 * Soft shades, which novels are full of (skies, walls, skin): etcpak weighs brightness only and leaves specks of colour there. A block
 * that hardly changes is also tried as one slanted plane, and the better of the two by all three colours is kept. [line]: blue first.
 */
void soften(const uint32_t *line, int W, uint64_t &block) {
    int lo[3] = { 255, 255, 255 }, hi[3] = { 0, 0, 0 }, sum[3] = { 0, 0, 0 }, sx[3] = { 0, 0, 0 }, sy[3] = { 0, 0, 0 };
    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) { uint32_t c = line[(size_t)y * W + x]; for (int k = 0; k < 3; k++) { int v = c >> (16 - 8 * k) & 255; lo[k] = std::min(lo[k], v); hi[k] = std::max(hi[k], v); sum[k] += v; sx[k] += v * (2 * x - 3); sy[k] += v * (2 * y - 3); } }
    if (hi[0] - lo[0] > 48 || hi[1] - lo[1] > 48 || hi[2] - lo[2] > 48) return;
    int o[3], h[3], v[3], O[3], H[3], V[3];
    for (int k = 0; k < 3; k++) {
        float m = sum[k] / 16.f, a = sx[k] / 40.f, b = sy[k] / 40.f, c = m - 1.5f * (a + b); int most = k == 1 ? 127 : 63; float q = most / 255.f;
        o[k] = clamp((int)(c * q + .5f), most); h[k] = clamp((int)((c + 4 * a) * q + .5f), most); v[k] = clamp((int)((c + 4 * b) * q + .5f), most);
        auto full = [&](int n) { return k == 1 ? n << 1 | n >> 6 : n << 2 | n >> 4; }; O[k] = full(o[k]); H[k] = full(h[k]); V[k] = full(v[k]);
    }
    uint32_t back[16]; DecodeRGB(&block, back, 4, 4); int was = 0, now = 0;
    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) {
        uint32_t c = line[(size_t)y * W + x], d = back[y * 4 + x];
        for (int k = 0; k < 3; k++) { int p = c >> (16 - 8 * k) & 255, e = p - (int)(d >> (8 * k) & 255), g = p - clamp((x * (H[k] - O[k]) + y * (V[k] - O[k]) + 4 * O[k] + 2) >> 2, 255); was += e * e; now += g * g; }
    }
    if (now >= was) return;
    uint32_t down = v[2] | v[1] << 6 | v[0] << 13, right = h[2] | h[1] << 6 | h[0] << 13, second = down | (right & 0x1FFF) << 19, first = (h[0] & 1) | 2 | (h[0] << 1 & 0x7C);
    first |= (o[2] & 7) << 7 | (o[2] & 0x18) << 8 | (o[2] & 0x20) << 11 | (o[1] & 0x3F) << 17 | (o[1] & 0x40) << 18 | (uint32_t)o[0] << 25; first |= g_flags[(o[0] & 0x20) | (o[1] & 0x20) >> 1 | (o[2] & 0x1E) >> 1];
    block = (uint64_t)__builtin_bswap32(first) | (uint64_t)__builtin_bswap32(second) << 32;
}

/** One row of blocks. Every 16th is unpacked again and compared: some pictures (fine dots, numbers stored as colours) don't bear packing. */
void row(void *v, int r) {
    Job &j = *(Job *)v; int W = j.blocks * 4, scale = j.half ? 2 : 1; thread_local std::vector<uint32_t> line; line.resize((size_t)W * 4);
    for (int y = 0; y < 4; y++) {
        uint32_t *o = line.data() + (size_t)y * W; int sy = std::min((r * 4 + y) * scale, j.h - 1), sy2 = std::min(sy + scale - 1, j.h - 1);
        for (int x = 0; x < W; x++) {
            int sx = std::min(x * scale, j.w - 1); if (!j.half) { o[x] = pixel(j, sx, sy); continue; }
            int sx2 = std::min(sx + 1, j.w - 1); uint32_t p[4] = { pixel(j, sx, sy), pixel(j, sx2, sy), pixel(j, sx, sy2), pixel(j, sx2, sy2) }, s = 0;
            // colours of see-through pixels must not bleed into the edge
            unsigned a = (p[0] >> 24) + (p[1] >> 24) + (p[2] >> 24) + (p[3] >> 24);
            for (int c = 0; c < 24; c += 8) { unsigned n = 0; if (a) { for (uint32_t q : p) n += (q >> c & 255) * (q >> 24); n = (n + a / 2) / a; } else { for (uint32_t q : p) n += q >> c & 255; n = (n + 2) / 4; } s |= n << c; }
            o[x] = s | (a + 2) / 4 << 24;
        }
    }
    int words = j.bytes == 1 ? 1 : j.alpha ? 2 : 1; uint64_t *to = j.to + (size_t)r * j.blocks * words;
    if (j.bytes == 1) CompressEacR(line.data(), to, j.blocks, W); else if (j.alpha) CompressEtc2Rgba(line.data(), to, j.blocks, W, true); else CompressEtc2Rgb(line.data(), to, j.blocks, W, true);
    if (j.bytes > 1) for (int b = 0; b < j.blocks; b++) soften(line.data() + b * 4, W, to[j.alpha ? b * 2 + 1 : b]);
    long miss = 0; int looked = 0; uint32_t back[16];
    for (int b = r * 7 % 16; b < j.blocks; b += 16) {
        if (j.bytes == 1) DecodeR(to + b, back, 4, 4); else if (j.alpha) DecodeRGBA(to + b * 2, back, 4, 4); else DecodeRGB(to + b, back, 4, 4);
        for (int i = 0; i < 16; i++) {
            uint32_t a = line[(size_t)(i / 4) * W + b * 4 + i % 4], c = back[i]; int al = j.bytes == 1 || !j.alpha ? 255 : a >> 24;
            // unpacked pixels have red first
            int d0 = (int)(a >> 16 & 255) - (int)(c & 255), d1 = j.bytes == 1 ? d0 : (int)(a >> 8 & 255) - (int)(c >> 8 & 255), d2 = j.bytes == 1 ? d0 : (int)(a & 255) - (int)(c >> 16 & 255), da = j.alpha ? (int)(a >> 24) - (int)(c >> 24) : 0;
            miss += (long)(d0 * d0 + d1 * d1 + d2 * d2) * al / 255 + da * da;
        }
        looked += 16;
    }
    j.miss += miss; j.looked += looked;
}

bool solid(const uint8_t *p, int w, int h, int stride) {
    for (int y = 0; y < h; y++) { const uint32_t *q = (const uint32_t *)(p + (size_t)y * stride); uint32_t all = ~0u; for (int x = 0; x < w; x++) all &= q[x]; if (all >> 24 != 255) return false; }
    return true;
}

// ---- what the engine calls ------------------------------------------------------------------------------------------------

struct Functions {
    void (*storage)(Enum, int, Enum, int, int); void (*sub)(Enum, int, int, int, int, int, Enum, Enum, const void *); void (*image)(Enum, int, int, int, int, int, Enum, Enum, const void *);
    void (*packed)(Enum, int, Enum, int, int, int, int, const void *); void (*packedSub)(Enum, int, int, int, int, int, Enum, int, const void *); void (*gone)(int, const unsigned *); void (*bind)(Enum, unsigned); void (*get)(Enum, int *); void (*param)(Enum, Enum, int);
    void (*attach)(Enum, Enum, Enum, unsigned, int); void (*attachAny)(Enum, Enum, unsigned, int); void (*attachMany)(Enum, Enum, Enum, unsigned, int, int); void (*mips)(Enum); void (*copySub)(Enum, int, int, int, int, int, int, int);
    void (*copy)(unsigned, Enum, int, int, int, int, unsigned, Enum, int, int, int, int, int, int, int); void (*bindImage)(unsigned, unsigned, int, unsigned char, int, Enum, Enum);
    void (*makeFrames)(int, unsigned *); void (*dropFrames)(int, const unsigned *); void (*bindFrame)(Enum, unsigned); void (*make)(int, unsigned *); void (*read)(int, int, int, int, Enum, Enum, void *); void (*store)(Enum, int);
    void (*blit)(int, int, int, int, int, int, int, int, unsigned, Enum); void (*makeBuffers)(int, unsigned *); void (*bindBuffer)(Enum, unsigned); void (*fill)(Enum, intptr_t, const void *, Enum); void *(*map)(Enum, intptr_t, intptr_t, unsigned); unsigned char (*unmap)(Enum);
    unsigned char (*is)(Enum); void (*on)(Enum); void (*off)(Enum); void (*choose)(Enum); const unsigned char *(*text)(Enum);
    unsigned (*check)(Enum); void (*attachBuffer)(Enum, Enum, Enum, unsigned); void (*attachLayer)(Enum, Enum, unsigned, int, int); void (*forget)(Enum, int, const Enum *); void (*forgetPart)(Enum, int, const Enum *, int, int, int, int);
    void (*getF)(Enum, float *); void (*getB)(Enum, unsigned char *); void (*wipeColor)(float, float, float, float); void (*wipeDepth)(float); void (*wipeStencil)(int); void (*maskColor)(unsigned char, unsigned char, unsigned char, unsigned char); void (*maskDepth)(unsigned char); void (*maskStencil)(unsigned);
    void (*clear)(unsigned); void (*clearF)(Enum, int, const float *); void (*clearI)(Enum, int, const int *); void (*clearU)(Enum, int, const unsigned *); void (*clearFI)(Enum, int, float, int);
    void (*draw1)(Enum, int, int, const void *); void (*draw2)(Enum, int, int); void (*draw3)(Enum, int, Enum, const void *, int); void (*draw4)(Enum, int, int, int); void (*draw5)(Enum, int, Enum, const void *, int); void (*draw6)(Enum, int, Enum, const void *, int, int);
    void (*draw7)(Enum, unsigned, unsigned, int, Enum, const void *); void (*draw8)(Enum, const void *); void (*draw9)(Enum, Enum, const void *); void (*draw10)(Enum, int, int, int, unsigned); void (*draw11)(Enum, int, Enum, const void *, int, int, unsigned);
    unsigned (*swap)(void *, void *);
} f;
void *(*lookUp)(const char *); void *(*lookIn)(void *, const char *, const void *);

/** A picture's life here: made but still empty (its place isn't taken yet), packed, or none of our business. */
enum State : uint8_t { NONE, EMPTY, PACKED };
struct Tex { State state; uint8_t levels; bool half, alpha, own, picture, tied; uint16_t w, h; Enum asked; short filled; int waits; double last; int plain, small; };
std::vector<Tex> all(65536); std::vector<unsigned> empty; std::mutex lock;

int ask(Enum what) { int v = 0; f.get(what, &v); return v; }
Tex *of(unsigned id) { return id && id < all.size() ? &all[id] : 0; }
int wide(Enum asked) { return asked == R8 ? 1 : asked == RGB8 || asked == SRGB8 ? 3 : 4; }
Enum order(Enum asked) { return asked == R8 ? RED : asked == RGB8 || asked == SRGB8 ? RGB : RGBA; }
void count(Tex &t, int plain, int small) { board.plain += (plain - t.plain) >> 10; board.small += (small - t.small) >> 10; t.plain = plain; t.small = small; }

/** Only what is worth it: strips and small pictures are often tables of colours, and take no room. */
bool wanted(Enum target, int levels, Enum asked, int w, int h) {
    if (target != TEXTURE_2D || w < 65 || h < 65 || w > 16384 || h > 16384) return false;
    if (asked == R8) return levels == 1 && (long)w * h >= 512 * 512;
    return (asked == RGBA8 || asked == SRGBA8 || asked == RGB8 || asked == SRGB8) && (long)w * h >= 256 * 256;
}

/** Kinds a game draws into. Any other is made at once: pictures that are packed already come in through calls of their own. */
bool drawable(Enum k) {
    switch (k) {
        case R8: case RGB8: case SRGB8: case RGBA8: case SRGBA8: case 0x822B: case 0x8D62: case 0x8056: case 0x8057: case 0x8059: case 0x906F: case 0x8C3A:   // RG8, RGB565, RGBA4, RGB5_A1, RGB10_A2 (and UI), R11F_G11F_B10F
        case 0x822D: case 0x822E: case 0x822F: case 0x8230: case 0x881A: case 0x8814:   // R16F, R32F, RG16F, RG32F, RGBA16F, RGBA32F
        case 0x81A5: case 0x81A6: case 0x88F0: case 0x8CAC: case 0x8CAD: return true;   // depth
    }
    return false;
}

/** Packs one level of the bound picture and hands it on; false: it has to stay as it is. */
bool pack(Tex &t, int level, int w, int h, const void *data, int stride) {
    if (level == 0) { t.alpha = wide(t.asked) == 4 && !solid((const uint8_t *)data, w, h, stride); t.half = board.level >= 2 && t.levels == 1 && (long)w * h >= 1024 * 1024 && t.asked != R8; }
    Job j; j.from = (const uint8_t *)data; j.w = w; j.h = h; j.bytes = wide(t.asked); j.stride = stride; j.alpha = t.alpha; j.half = t.half; int pw = t.half ? (w + 1) / 2 : w, ph = t.half ? (h + 1) / 2 : h;
    j.blocks = (pw + 3) / 4; j.high = (ph + 3) / 4; static std::vector<uint64_t> to; to.resize((size_t)j.blocks * j.high * (t.alpha ? 2 : 1)); j.to = to.data();
    hands.run(j.high, row, &j);
    double miss = j.looked ? (double)j.miss / j.looked / (j.bytes == 1 ? 3 : t.alpha ? 4 : 3) : 0;
    if (level == 0 && miss > 80) { board.kept++; return false; }   // 29 dB: one would see it
    bool s = t.asked == SRGBA8 || t.asked == SRGB8; Enum as = j.bytes == 1 ? EAC_R : t.alpha ? (s ? ETC_SRGBA : ETC_RGBA) : (s ? ETC_SRGB : ETC_RGB); int bytes = (int)(to.size() * 8);
    if (level == 0) { f.param(TEXTURE_2D, MAX_LEVEL, t.levels - 1); count(t, 0, 0); }
    f.packed(TEXTURE_2D, level, as, pw, ph, 0, bytes, to.data()); count(t, t.plain + w * h * (j.bytes == 1 ? 1 : 4), t.small + bytes); t.state = PACKED; if (bytes > 4 << 20) { std::vector<uint64_t>().swap(to); }
    return true;
}


/** The packed blocks of a picture, back from the graphics chip: as numbers of the same size, which can be read. Needs OpenGL ES 3.2 or the extension. */
bool blocks(unsigned id, const Tex &t, int w, int h, int level, std::vector<uint64_t> &to) {
    if (!f.copy || !f.makeFrames || !f.read) return false;
    int bw = (w + 3) / 4, bh = (h + 3) / 4; bool wideBlocks = t.alpha; unsigned mid = 0, frame = 0; int tex = ask(TEXTURE_BINDING), readFrame = ask(0x8CAA), pack = ask(0x88ED), align = ask(0x0D05); to.assign((size_t)bw * bh * 2, 0);
    f.make(1, &mid); f.bind(TEXTURE_2D, mid); f.storage(TEXTURE_2D, 1, wideBlocks ? 0x8D70 : 0x823C, bw, bh);   // RGBA32UI, RG32UI
    f.copy(id, TEXTURE_2D, level, 0, 0, 0, mid, TEXTURE_2D, 0, 0, 0, 0, w, h, 1);
    f.makeFrames(1, &frame); f.bindFrame(0x8CA8, frame); f.attach(0x8CA8, 0x8CE0, TEXTURE_2D, mid, 0); if (pack) f.bindBuffer(0x88EB, 0); f.store(0x0D05, 1);
    std::vector<uint32_t> raw((size_t)bw * bh * 4); f.read(0, 0, bw, bh, 0x8D99, 0x1405, raw.data());   // RGBA_INTEGER, UNSIGNED_INT
    for (size_t i = 0; i < (size_t)bw * bh; i++) { if (wideBlocks) memcpy(&to[i * 2], &raw[i * 4], 16); else memcpy(&to[i], &raw[i * 4], 8); }
    f.store(0x0D05, align); if (pack) f.bindBuffer(0x88EB, pack); f.bindFrame(0x8CA8, readFrame); f.dropFrames(1, &frame); f.bind(TEXTURE_2D, tex); f.gone(1, &mid); return true;
}

/** The plain picture after all: something else than looking at it is going to be done with it. To be called with the lock. */
void plain(unsigned id) {
    Tex *t = of(id); if (!t || t->state == NONE) return; State was = t->state; t->state = NONE; t->own = was == PACKED;
    int before = ask(TEXTURE_BINDING); if ((unsigned)before != id) f.bind(TEXTURE_2D, id);
    if (was == EMPTY) f.storage(TEXTURE_2D, t->levels, t->asked, t->w, t->h);
    else for (int l = 0, w = t->w, h = t->h; l < t->levels; l++, w = std::max(1, w / 2), h = std::max(1, h / 2)) {
        int pw = t->half ? (w + 1) / 2 : w, ph = t->half ? (h + 1) / 2 : h, W = (pw + 3) & ~3, H = (ph + 3) & ~3; std::vector<uint64_t> b; std::vector<uint32_t> big;
        if (blocks(id, *t, pw, ph, l, b)) { big.resize((size_t)W * H); if (t->asked == R8) DecodeR(b.data(), big.data(), W, H); else if (t->alpha) DecodeRGBA(b.data(), big.data(), W, H); else DecodeRGB(b.data(), big.data(), W, H); }
        int n = wide(t->asked), s = t->half ? 2 : 1; std::vector<uint8_t> o((size_t)w * h * n);
        if (!big.empty()) for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { uint32_t c = big[(size_t)(y / s) * W + x / s]; for (int k = 0; k < n; k++) o[((size_t)y * w + x) * n + k] = k == 3 && !t->alpha ? 255 : c >> (8 * k); }
        int align = ask(UNPACK_ALIGNMENT); f.store(UNPACK_ALIGNMENT, 1); f.image(TEXTURE_2D, l, t->asked, w, h, 0, order(t->asked), UNSIGNED_BYTE, o.data()); f.store(UNPACK_ALIGNMENT, align);
    }
    if ((unsigned)before != id) f.bind(TEXTURE_2D, before);
    count(*t, 0, 0);
}
// ---- surfaces nobody has drawn into yet -----------------------------------------------------------------------------------

struct Tie { Enum at, target; unsigned id; int level; };
/** What waits at a surface: its pictures, and how it was wiped (Unity wipes each one when it is made). */
struct Wait { std::vector<Tie> list; unsigned mask = 0; float color[4] = { 0, 0, 0, 0 }, depth = 1; int stencil = 0; };
std::map<unsigned, Wait> ties; unsigned drawn = 0; bool open_ = false;   // by surface (framebuffer); the one drawn into now, and whether it still waits
Enum bindingOf(Enum target) { return target == 0x8CA8 ? 0x8CAA : 0x8CA6; }
int sizeOf(const Tex &t) { int b = t.asked == R8 ? 1 : t.asked == 0x81A5 || t.asked == 0x8D62 || t.asked == 0x8056 || t.asked == 0x822B ? 2 : t.asked == 0x881A ? 8 : t.asked == 0x8814 ? 16 : 4; return (int)t.w * t.h * b; }

/** Gives a surface its room and ties it together, as the engine asked for long ago. */
void settle(unsigned frame) {
    auto i = ties.find(frame); if (i == ties.end()) return; Wait w = std::move(i->second); ties.erase(i);
    unsigned was = ask(0x8CA6); if (was != frame) f.bindFrame(0x8CA9, frame);
    for (const Tie &t : w.list) { if (Tex *x = of(t.id)) { x->tied = false; plain(t.id); } f.attach(0x8CA9, t.at, t.target, t.id, t.level); }
    if (w.mask) {
        float color[4], depth = 1; unsigned char paint[4], deep = 1; int stencil = ask(0x0B91), front = ask(0x0B98); bool cut = f.is(0x0C11); f.getF(0x0C22, color); f.getF(0x0B73, &depth); f.getB(0x0C23, paint); f.getB(0x0B72, &deep);
        if (cut) f.off(0x0C11); f.wipeColor(w.color[0], w.color[1], w.color[2], w.color[3]); f.wipeDepth(w.depth); f.wipeStencil(w.stencil); f.maskColor(1, 1, 1, 1); f.maskDepth(1); f.maskStencil(~0u); f.clear(w.mask);
        f.wipeColor(color[0], color[1], color[2], color[3]); f.wipeDepth(depth); f.wipeStencil(stencil); f.maskColor(paint[0], paint[1], paint[2], paint[3]); f.maskDepth(deep); f.maskStencil(front); if (cut) f.on(0x0C11);
    }
    if (was != frame) f.bindFrame(0x8CA9, was); open_ = ties.count(drawn) != 0;
}
void untie(unsigned frame, Enum at) {
    auto i = ties.find(frame); if (i == ties.end()) return; auto &l = i->second.list;
    for (size_t k = 0; k < l.size();) if (l[k].at == at) { if (Tex *x = of(l[k].id)) { x->tied = false; empty.push_back(l[k].id); } l.erase(l.begin() + k); } else k++;
    if (l.empty()) { ties.erase(i); open_ = ties.count(drawn) != 0; }
}
inline void before() { if (open_) { std::lock_guard<std::mutex> l(lock); settle(drawn); } }
/** Another function wants the place at this surface. True: it had to wait with the others and is done. */
bool tie(Enum target, Enum at, Enum kind, unsigned id, int level) {
    std::lock_guard<std::mutex> l(lock); unsigned frame = ask(bindingOf(target)); if (!frame) return false; untie(frame, at); Tex *t = of(id); if (!t || t->state == NONE) return false;
    if (t->state != EMPTY || kind != TEXTURE_2D || level) { plain(id); return false; }
    t->tied = true; count(*t, sizeOf(*t), 0); ties[frame].list.push_back({ at, kind, id, level }); open_ = ties.count(drawn) != 0; return true;
}

void myBindFrame(Enum target, unsigned id) {
    f.bindFrame(target, id); if (target != 0x8CA8) { drawn = id; open_ = !ties.empty() && ties.count(id); } else if (!ties.empty() && ties.count(id)) { std::lock_guard<std::mutex> l(lock); settle(id); }
}
void myDropFrames(int n, const unsigned *ids) {
    { std::lock_guard<std::mutex> l(lock); for (int i = 0; i < n; i++) { auto k = ties.find(ids[i]); if (k == ties.end()) continue; for (const Tie &t : k->second.list) if (Tex *x = of(t.id)) { x->tied = false; empty.push_back(t.id); } ties.erase(k); } open_ = ties.count(drawn) != 0; } f.dropFrames(n, ids);
}
void myBind(Enum target, unsigned id) {
    f.bind(target, id); if (target != TEXTURE_2D) return; Tex *t = of(id); if (t && t->tied) { std::lock_guard<std::mutex> l(lock); for (auto &k : ties) for (const Tie &x : k.second.list) if (x.id == id) { settle(k.first); return; } }
}
unsigned myCheck(Enum target) { { std::lock_guard<std::mutex> l(lock); if (!ties.empty() && ties.count(ask(bindingOf(target)))) return 0x8CD5; } return f.check(target); }
void myAttachBuffer(Enum a, Enum b, Enum c, unsigned d) { { std::lock_guard<std::mutex> l(lock); if (!ties.empty()) untie(ask(bindingOf(a)), b); } f.attachBuffer(a, b, c, d); }
void myAttachLayer(Enum a, Enum b, unsigned id, int c, int d) { { std::lock_guard<std::mutex> l(lock); if (!ties.empty()) untie(ask(bindingOf(a)), b); } f.attachLayer(a, b, id, c, d); }
void myForget(Enum a, int n, const Enum *b) { if (open_ && a != 0x8CA8) return; f.forget(a, n, b); }
void myForgetPart(Enum a, int n, const Enum *b, int c, int d, int e, int g) { if (open_ && a != 0x8CA8) return; f.forgetPart(a, n, b, c, d, e, g); }
void myClear(unsigned a) {
    // nothing to see yet: the wipe waits as well
    if (open_ && f.wipeColor && f.wipeDepth && f.wipeStencil && f.maskColor && f.maskDepth && f.maskStencil && f.getF && f.getB) {
        std::lock_guard<std::mutex> l(lock); auto i = ties.find(drawn); unsigned char paint[4] = { 1, 1, 1, 1 }; f.getB(0x0C23, paint); bool whole = i != ties.end() && (!(a & 0x4000) || (paint[0] && paint[1] && paint[2] && paint[3]));
        if (whole && f.is(0x0C11)) { int box[4] = { 0, 0, 0, 0 }; f.get(0x0C10, box); for (const Tie &t : i->second.list) if (Tex *x = of(t.id)) whole = whole && box[0] <= 0 && box[1] <= 0 && box[0] + box[2] >= x->w && box[1] + box[3] >= x->h; }
        if (whole) { Wait &w = i->second; w.mask |= a; if (a & 0x4000) f.getF(0x0C22, w.color); if (a & 0x100) f.getF(0x0B73, &w.depth); if (a & 0x400) w.stencil = ask(0x0B91); return; }
    }
    before(); f.clear(a);
}
void myClearF(Enum a, int b, const float *c) { before(); f.clearF(a, b, c); }
void myClearI(Enum a, int b, const int *c) { before(); f.clearI(a, b, c); }
void myClearU(Enum a, int b, const unsigned *c) { before(); f.clearU(a, b, c); }
void myClearFI(Enum a, int b, float c, int d) { before(); f.clearFI(a, b, c, d); }
void myBlit(int a, int b, int c, int d, int e, int g, int h, int i, unsigned j, Enum k) { before(); f.blit(a, b, c, d, e, g, h, i, j, k); }
void myRead(int a, int b, int c, int d, Enum e, Enum g, void *h) { before(); f.read(a, b, c, d, e, g, h); }
void myDraw1(Enum a, int b, int c, const void *d) { before(); f.draw1(a, b, c, d); }
void myDraw2(Enum a, int b, int c) { before(); f.draw2(a, b, c); }
void myDraw3(Enum a, int b, Enum c, const void *d, int e) { before(); f.draw3(a, b, c, d, e); }
void myDraw4(Enum a, int b, int c, int d) { before(); f.draw4(a, b, c, d); }
void myDraw5(Enum a, int b, Enum c, const void *d, int e) { before(); f.draw5(a, b, c, d, e); }
void myDraw6(Enum a, int b, Enum c, const void *d, int e, int g) { before(); f.draw6(a, b, c, d, e, g); }
void myDraw7(Enum a, unsigned b, unsigned c, int d, Enum e, const void *g) { before(); f.draw7(a, b, c, d, e, g); }
void myDraw8(Enum a, const void *b) { before(); f.draw8(a, b); }
void myDraw9(Enum a, Enum b, const void *c) { before(); f.draw9(a, b, c); }
void myDraw10(Enum a, int b, int c, int d, unsigned e) { before(); f.draw10(a, b, c, d, e); }
void myDraw11(Enum a, int b, Enum c, const void *d, int e, int g, unsigned h) { before(); f.draw11(a, b, c, d, e, g, h); }

void plainBound(Enum target) { if (target == TEXTURE_2D) { std::lock_guard<std::mutex> l(lock); plain(ask(TEXTURE_BINDING)); } }
void plainOf(unsigned id) { std::lock_guard<std::mutex> l(lock); plain(id); }

/** A picture that goes away takes its ties along. */
void release(unsigned id) { for (auto k = ties.begin(); k != ties.end();) { auto &l = k->second.list; for (size_t i = 0; i < l.size();) if (l[i].id == id) l.erase(l.begin() + i); else i++; if (l.empty()) k = ties.erase(k); else ++k; } open_ = ties.count(drawn) != 0; }

void myStorage(Enum target, int levels, Enum asked, int w, int h) {
    if (target == TEXTURE_2D) {
        std::lock_guard<std::mutex> l(lock); unsigned id = ask(TEXTURE_BINDING); Tex *t = of(id);
        if (t) {
            count(*t, 0, 0); if (t->tied) release(id); *t = Tex(); if (drawable(asked) && (long)w * h >= 64 * 64 && w < 65536 && h < 65536) { t->state = EMPTY; t->picture = wanted(target, levels, asked, w, h); t->levels = levels; t->asked = asked; t->w = w; t->h = h; empty.push_back(id); return; }
        }
    }
    f.storage(target, levels, asked, w, h);
}
void mySub(Enum target, int level, int x, int y, int w, int h, Enum how, Enum type, const void *data) {
    if (target == TEXTURE_2D) {
        std::lock_guard<std::mutex> l(lock); unsigned id = ask(TEXTURE_BINDING); Tex *t = of(id);
        if (t && t->state == EMPTY && (!t->picture || t->tied)) plain(id);
        else if (t && t->state != NONE) {
            int W = std::max(1, t->w >> level), H = std::max(1, t->h >> level); bool whole = !x && !y && w == W && h == H && data && type == UNSIGNED_BYTE && how == order(t->asked) && !ask(UNPACK_BUFFER) && !ask(UNPACK_ROW_LENGTH);
            int a = ask(UNPACK_ALIGNMENT), stride = (w * wide(t->asked) + a - 1) / a * a;
            // a picture that is painted anew again and again (writing, a film) stays plain: packing it each time costs more than it saves
            if (level == 0) { double n = now(); t->filled = t->filled && n - t->last > 20 ? 1 : t->filled + 1; t->last = n; }
            if (whole && t->state == PACKED && level == 0 && t->filled >= 3) {
                bool one = t->levels == 1; count(*t, 0, 0); if (one) { t->state = NONE; t->own = true; f.image(TEXTURE_2D, 0, t->asked, w, h, 0, how, type, data); return; }
            }
            if (whole && (level == 0 || t->state == PACKED) && pack(*t, level, w, h, data, stride)) return;
            if (whole && t->state == PACKED && t->levels == 1) { count(*t, 0, 0); t->state = NONE; t->own = true; f.image(TEXTURE_2D, 0, t->asked, w, h, 0, how, type, data); return; }
            plain(id);
        }
    }
    f.sub(target, level, x, y, w, h, how, type, data);
}
void myPackedSub(Enum target, int level, int x, int y, int w, int h, Enum how, int bytes, const void *data) { plainBound(target); f.packedSub(target, level, x, y, w, h, how, bytes, data); }
void myImage(Enum target, int level, int in, int w, int h, int b, Enum how, Enum type, const void *data) {
    if (target == TEXTURE_2D && level == 0) { std::lock_guard<std::mutex> l(lock); if (Tex *t = of(ask(TEXTURE_BINDING))) { count(*t, 0, 0); *t = Tex(); } }
    f.image(target, level, in, w, h, b, how, type, data);
}
void myGone(int n, const unsigned *ids) { { std::lock_guard<std::mutex> l(lock); for (int i = 0; i < n; i++) if (Tex *t = of(ids[i])) { count(*t, 0, 0); if (t->tied) release(ids[i]); *t = Tex(); } } f.gone(n, ids); }
void myAttach(Enum a, Enum b, Enum c, unsigned id, int l) { if (tie(a, b, c, id, l)) return; f.attach(a, b, c, id, l); }
void myAttachAny(Enum a, Enum b, unsigned id, int l) { if (tie(a, b, TEXTURE_2D, id, l ? l : -1)) return; f.attachAny(a, b, id, l); }
void myAttachMany(Enum a, Enum b, Enum c, unsigned id, int l, int n) { if (tie(a, b, c, id, l ? l : -1)) return; f.attachMany(a, b, c, id, l, n); }
void myMips(Enum t) { plainBound(t); f.mips(t); }
void myCopySub(Enum t, int a, int b, int c, int d, int e, int g, int h) { plainBound(t); f.copySub(t, a, b, c, d, e, g, h); }
void myCopy(unsigned a, Enum b, int c, int d, int e, int g, unsigned h, Enum i, int j, int k, int l, int m, int n, int o, int p) { plainOf(a); plainOf(h); f.copy(a, b, c, d, e, g, h, i, j, k, l, m, n, o, p); }
void myBindImage(unsigned a, unsigned id, int c, unsigned char d, int e, Enum g, Enum h) { if (id) plainOf(id); f.bindImage(a, id, c, d, e, g, h); }

// ---- what the driver says no to --------------------------------------------------------------------------------------------

std::string chip, refusals; void (*askProgram)(unsigned, Enum, int *); void (*askShader)(unsigned, Enum, int *); void (*programSays)(unsigned, int, int *, char *); void (*shaderSays)(unsigned, int, int *, char *);
void refused(unsigned id, void (*says)(unsigned, int, int *, char *)) {
    std::lock_guard<std::mutex> l(lock); if (board.refused++ >= 8 || !says) return; char text[600]; int n = 0; says(id, sizeof text, &n, text); if (n <= 0) return; std::string t(text, std::min<size_t>(n, sizeof text - 1));
    for (char &c : t) if (c == '\n' || c == '\r') c = ' '; refusals += t + "\n";
}
void myAskProgram(unsigned id, Enum what, int *to) { askProgram(id, what, to); if (what == 0x8B82 && to && !*to) refused(id, programSays); }
void myAskShader(unsigned id, Enum what, int *to) { askShader(id, what, to); if (what == 0x8B81 && to && !*to) refused(id, shaderSays); }

// ---- looking at the screen ------------------------------------------------------------------------------------------------

int surfaceWidth, surfaceHeight; unsigned (*query)(void *, void *, int, int *);
const int EYE_W = 240, EYE_H = 135; int gaps[240], gap = 0; double swapped = 0;   // how long each of the last pictures took, while something moved (ms * 10)
struct { unsigned frame, tex, buffer; bool asked, ready, broken; double last, since, start; std::vector<uint8_t> seen; } eye;

void think(const uint8_t *p, double t) {
    size_t n = (size_t)EYE_W * EYE_H; int dark = 0, white = 0, pink = 0, moved = 0; bool first = eye.seen.empty(); if (first) eye.seen.resize(n * 4);
    for (size_t i = 0; i < n; i++) {
        const uint8_t *a = p + i * 4; uint8_t *b = eye.seen.data() + i * 4; int d = std::max(abs(a[0] - b[0]), std::max(abs(a[1] - b[1]), abs(a[2] - b[2]))); moved += d > 3;
        dark += a[0] < 10 && a[1] < 10 && a[2] < 10; white += a[0] > 250 && a[1] > 250 && a[2] > 250; pink += a[0] > 235 && a[1] < 25 && a[2] > 235;
    }
    // compared with the last picture that was different, so that something very slow counts as moving in the end
    if (moved || first) { memcpy(eye.seen.data(), p, n * 4); eye.since = t; }
    board.still = (int)((t - eye.since) * 1000); board.dark = (int)(dark * 1000 / n); board.white = (int)(white * 1000 / n); board.pink = (int)(pink * 1000 / n); board.looks++;
}
void look() {
    double t = now(); if (eye.broken || t - eye.last < 0.1) return; if (!f.blit || !f.map || !f.makeFrames) { eye.broken = true; return; } eye.last = t;
    int buffer = ask(0x88ED);
    if (!eye.ready) {
        int tex = ask(TEXTURE_BINDING), frame = ask(0x8CAA); f.make(1, &eye.tex); f.bind(TEXTURE_2D, eye.tex); f.storage(TEXTURE_2D, 1, RGBA8, EYE_W, EYE_H); f.bind(TEXTURE_2D, tex);
        f.makeFrames(1, &eye.frame); f.bindFrame(0x8CA8, eye.frame); f.attach(0x8CA8, 0x8CE0, TEXTURE_2D, eye.tex, 0); f.bindFrame(0x8CA8, frame);
        f.makeBuffers(1, &eye.buffer); f.bindBuffer(0x88EB, eye.buffer); f.fill(0x88EB, EYE_W * EYE_H * 4, 0, 0x88E1); eye.ready = true; eye.start = t;
    } else f.bindBuffer(0x88EB, eye.buffer);
    // what was asked for the last time has long arrived: nobody waits
    if (eye.asked) if (void *p = f.map(0x88EB, 0, EYE_W * EYE_H * 4, 1)) { think((const uint8_t *)p, t); f.unmap(0x88EB); }
    int from = ask(0x8CAA), to = ask(0x8CA6), align = ask(0x0D05); bool cut = f.is(0x0C11);
    f.bindFrame(0x8CA8, 0); f.bindFrame(0x8CA9, eye.frame); if (cut) f.off(0x0C11);
    f.blit(0, 0, surfaceWidth, surfaceHeight, 0, 0, EYE_W, EYE_H, 0x4000, 0x2601); f.bindFrame(0x8CA8, eye.frame); f.store(0x0D05, 4); f.read(0, 0, EYE_W, EYE_H, RGBA, UNSIGNED_BYTE, 0); eye.asked = true;
    if (cut) f.on(0x0C11); f.store(0x0D05, align); f.bindFrame(0x8CA8, from); f.bindFrame(0x8CA9, to); f.bindBuffer(0x88EB, buffer);
}

unsigned mySwap(void *display, void *surface) {
    board.swaps++; double t = now();
    if (swapped && board.still < 1000 && t - swapped < 1) {
        gaps[gap++ % 240] = (int)((t - swapped) * 10000);
        // the slow quarter counts: that is what one feels
        if (gap >= 240 && gap % 60 == 0) { int s[240]; memcpy(s, gaps, sizeof s); std::nth_element(s, s + 180, s + 240); board.pace = s[180]; }
    }
    swapped = t; if (chip.empty() && f.text) { const unsigned char *n = f.text(0x1F01); if (n) { std::lock_guard<std::mutex> l(lock); chip = (const char *)n; } }
    if (f.get && f.bindFrame) {
        if (query && (!surfaceWidth || board.swaps % 60 == 0)) { query(display, surface, 0x3057, &surfaceWidth); query(display, surface, 0x3056, &surfaceHeight); }
        // made but never painted: from now on it is what the engine asked for
        if (!empty.empty()) { std::lock_guard<std::mutex> l(lock); size_t n = 0; for (unsigned id : empty) { Tex *t = of(id); if (t->state != EMPTY || t->tied) continue; if (++t->waits > 2) plain(id); else empty[n++] = id; } empty.resize(n); }
        if (surfaceWidth) look();
    }
    return f.swap(display, surface);
}

/** What the engine gets when it asks for a function by name. */
void *answer(const char *n, void *r) {
    if (!n || !r) return r;
#define MINE(name, to, mine) if (!strcmp(n, name)) { if (r != (void *)mine) *(void **)&f.to = r; return board.level ? (void *)mine : r; }
    if (!f.get && !strncmp(n, "gl", 2)) {
        struct { const char *n; void **to; } want[] = { { "glGetIntegerv", (void **)&f.get }, { "glBindTexture", (void **)&f.bind }, { "glTexParameteri", (void **)&f.param }, { "glCompressedTexImage2D", (void **)&f.packed }, { "glGenFramebuffers", (void **)&f.makeFrames }, { "glDeleteFramebuffers", (void **)&f.dropFrames }, { "glBindFramebuffer", (void **)&f.bindFrame },
            { "glGenTextures", (void **)&f.make }, { "glReadPixels", (void **)&f.read }, { "glPixelStorei", (void **)&f.store }, { "glBlitFramebuffer", (void **)&f.blit }, { "glGenBuffers", (void **)&f.makeBuffers }, { "glBindBuffer", (void **)&f.bindBuffer }, { "glBufferData", (void **)&f.fill }, { "glMapBufferRange", (void **)&f.map }, { "glUnmapBuffer", (void **)&f.unmap },
            { "glIsEnabled", (void **)&f.is }, { "glEnable", (void **)&f.on }, { "glDisable", (void **)&f.off }, { "glTexStorage2D", (void **)&f.storage }, { "glTexSubImage2D", (void **)&f.sub }, { "glTexImage2D", (void **)&f.image }, { "glDeleteTextures", (void **)&f.gone }, { "glFramebufferTexture2D", (void **)&f.attach }, { "glCopyImageSubData", (void **)&f.copy }, { "glGetString", (void **)&f.text }, { "glGetFloatv", (void **)&f.getF }, { "glGetBooleanv", (void **)&f.getB }, { "glClearColor", (void **)&f.wipeColor }, { "glClearDepthf", (void **)&f.wipeDepth }, { "glClearStencil", (void **)&f.wipeStencil },
            { "glColorMask", (void **)&f.maskColor }, { "glDepthMask", (void **)&f.maskDepth }, { "glStencilMask", (void **)&f.maskStencil } };
        for (auto &w : want) if (!*w.to) *w.to = lookUp(w.n);
        if (!f.copy) *(void **)&f.copy = lookUp("glCopyImageSubDataEXT");
    }
    if (!strcmp(n, "glGetProgramiv")) { if (r != (void *)myAskProgram) *(void **)&askProgram = r; *(void **)&programSays = lookUp("glGetProgramInfoLog"); return (void *)myAskProgram; }
    if (!strcmp(n, "glGetShaderiv")) { if (r != (void *)myAskShader) *(void **)&askShader = r; *(void **)&shaderSays = lookUp("glGetShaderInfoLog"); return (void *)myAskShader; }
    MINE("glTexStorage2D", storage, myStorage) MINE("glTexSubImage2D", sub, mySub) MINE("glCompressedTexSubImage2D", packedSub, myPackedSub) MINE("glTexImage2D", image, myImage) MINE("glDeleteTextures", gone, myGone) MINE("glFramebufferTexture2D", attach, myAttach) MINE("glFramebufferTexture", attachAny, myAttachAny)
    MINE("glFramebufferTexture2DMultisampleEXT", attachMany, myAttachMany) MINE("glGenerateMipmap", mips, myMips) MINE("glCopyTexSubImage2D", copySub, myCopySub) MINE("glCopyImageSubData", copy, myCopy) MINE("glCopyImageSubDataEXT", copy, myCopy) MINE("glCopyImageSubDataOES", copy, myCopy) MINE("glBindImageTexture", bindImage, myBindImage)
    MINE("glBindFramebuffer", bindFrame, myBindFrame) MINE("glDeleteFramebuffers", dropFrames, myDropFrames) MINE("glBindTexture", bind, myBind) MINE("glCheckFramebufferStatus", check, myCheck) MINE("glFramebufferRenderbuffer", attachBuffer, myAttachBuffer) MINE("glFramebufferTextureLayer", attachLayer, myAttachLayer)
    MINE("glInvalidateFramebuffer", forget, myForget) MINE("glInvalidateSubFramebuffer", forgetPart, myForgetPart) MINE("glClear", clear, myClear) MINE("glClearBufferfv", clearF, myClearF) MINE("glClearBufferiv", clearI, myClearI) MINE("glClearBufferuiv", clearU, myClearU) MINE("glClearBufferfi", clearFI, myClearFI)
    MINE("glBlitFramebuffer", blit, myBlit) MINE("glReadPixels", read, myRead) MINE("glDrawElements", draw1, myDraw1) MINE("glDrawArrays", draw2, myDraw2) MINE("glDrawElementsInstanced", draw3, myDraw3) MINE("glDrawArraysInstanced", draw4, myDraw4)
    for (const char *end : { "", "EXT", "OES" }) { char b[64];
#define ALSO(name, to, mine) if (!strcmp(n, strcat(strcpy(b, name), end))) { if (r != (void *)mine) *(void **)&f.to = r; return board.level ? (void *)mine : r; }
        ALSO("glDrawElementsBaseVertex", draw5, myDraw5) ALSO("glDrawElementsInstancedBaseVertex", draw6, myDraw6) ALSO("glDrawArraysInstancedBaseInstance", draw10, myDraw10) ALSO("glDrawElementsInstancedBaseVertexBaseInstance", draw11, myDraw11) }
    MINE("glDrawRangeElements", draw7, myDraw7) MINE("glDrawArraysIndirect", draw8, myDraw8) MINE("glDrawElementsIndirect", draw9, myDraw9)
    return r;
}
void *myLookUp(const char *n) { return answer(n, lookUp(n)); }
void *myLookIn(void *in, const char *n) {
    void *r = lookIn ? lookIn(in, n, __builtin_return_address(0)) : dlsym(in, n); if (!n || strncmp(n, "gl", 2)) return r;
    if (!lookUp) { void *egl = dlopen("libEGL.so", RTLD_NOW); *(void **)&lookUp = egl ? dlsym(egl, "eglGetProcAddress") : 0; } return lookUp ? answer(n, r) : r;
}

/** Puts [mine] in the place where a library looks for the function [name]; what was there comes back. */
void *instead(const dl_phdr_info *lib, const char *name, void *mine) {
    const ElfW(Dyn) *d = 0; for (int i = 0; i < lib->dlpi_phnum; i++) if (lib->dlpi_phdr[i].p_type == PT_DYNAMIC) d = (const ElfW(Dyn) *)(lib->dlpi_addr + lib->dlpi_phdr[i].p_vaddr);
    const ElfW(Rela) *r = 0; size_t size = 0; const ElfW(Sym) *syms = 0; const char *names = 0;
    for (; d && d->d_tag != DT_NULL; d++) { uintptr_t at = lib->dlpi_addr + d->d_un.d_ptr; if (d->d_tag == DT_JMPREL) r = (const ElfW(Rela) *)at; else if (d->d_tag == DT_PLTRELSZ) size = d->d_un.d_val; else if (d->d_tag == DT_SYMTAB) syms = (const ElfW(Sym) *)at; else if (d->d_tag == DT_STRTAB) names = (const char *)at; }
    if (!r || !syms || !names) return 0;
    for (size_t i = 0; i < size / sizeof *r; i++) if (!strcmp(names + syms[ELF64_R_SYM(r[i].r_info)].st_name, name)) {
        void **slot = (void **)(lib->dlpi_addr + r[i].r_offset); uintptr_t page = sysconf(_SC_PAGESIZE), at = (uintptr_t)slot & ~(page - 1); void *was = *slot;
        if (mprotect((void *)at, page, PROT_READ | PROT_WRITE)) return 0; *slot = mine; mprotect((void *)at, page, PROT_READ); return was;
    }
    return 0;
}
int found(dl_phdr_info *lib, size_t, void *done) {
    const char *n = lib->dlpi_name ? strrchr(lib->dlpi_name, '/') : 0; if (!n || strcmp(n, "/libunity.so")) return 0;
    void *egl = dlopen("libEGL.so", RTLD_NOW); *(void **)&query = egl ? dlsym(egl, "eglQuerySurface") : 0;
    if (void *was = instead(lib, "eglGetProcAddress", (void *)myLookUp)) *(void **)&lookUp = was; else return 1;
    instead(lib, "dlsym", (void *)myLookIn); if (void *was = instead(lib, "eglSwapBuffers", (void *)mySwap)) *(void **)&f.swap = was;
    *(bool *)done = true; return 1;
}
} // namespace

/** To be called when the engine is loaded and has no surface yet. [level]: 0 only watch the picture, 1 pack pictures, 2 also halve the large ones. The address of what it writes down, or 0. */
extern "C" JNIEXPORT jlong JNICALL Java_dev_unidroid_runtime_GamePictures_begin(JNIEnv *, jclass, jint level) {
    *(void **)&lookIn = dlsym(RTLD_DEFAULT, "__loader_dlsym"); board.level = level; bool done = false; dl_iterate_phdr(found, &done); return done ? (jlong)(intptr_t)&board : 0;
}
extern "C" JNIEXPORT jlong JNICALL Java_dev_unidroid_runtime_GamePictures_board(JNIEnv *, jclass) { return f.swap ? (jlong)(intptr_t)&board : 0; }
extern "C" JNIEXPORT void JNICALL Java_dev_unidroid_runtime_GamePictures_wish(JNIEnv *, jclass, jint what) { board.wish = what; }
extern "C" JNIEXPORT jint JNICALL Java_dev_unidroid_runtime_GamePictures_look(JNIEnv *, jclass, jint what) { const int *b = (const int *)&board; return what >= 0 && what < board.size ? b[what] : -1; }

/** 0: the name of the graphics chip; 1: what the driver said to the game's effects it refused. */
extern "C" JNIEXPORT jstring JNICALL Java_dev_unidroid_runtime_GamePictures_text(JNIEnv *env, jclass, jint what) {
    std::string t; { std::lock_guard<std::mutex> l(lock); t = what ? refusals : chip; } for (char &c : t) if (c & 0x80) c = '?'; return env->NewStringUTF(t.c_str());
}

/** For checks: packs plain pixels and unpacks them again. The mean square difference times 1000; the time in microseconds goes to [took]. */
extern "C" __attribute__((visibility("default"))) int unidroid_pack(const uint8_t *from, int w, int h, int bytes, int half, uint8_t *back, int *took) {
    Job j; j.from = from; j.w = w; j.h = h; j.bytes = bytes; j.stride = w * bytes; double t = now(); j.alpha = bytes == 4 && !solid(from, w, h, j.stride); j.half = half; int pw = half ? (w + 1) / 2 : w, ph = half ? (h + 1) / 2 : h; j.blocks = (pw + 3) / 4; j.high = (ph + 3) / 4;
    std::vector<uint64_t> to((size_t)j.blocks * j.high * (j.alpha ? 2 : 1)); j.to = to.data(); hands.run(j.high, row, &j); *took = (int)((now() - t) * 1e6);
    int W = j.blocks * 4, H = j.high * 4; std::vector<uint32_t> big((size_t)W * H); if (bytes == 1) DecodeR(to.data(), big.data(), W, H); else if (j.alpha) DecodeRGBA(to.data(), big.data(), W, H); else DecodeRGB(to.data(), big.data(), W, H);
    double miss = 0; for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { uint32_t c = big[(size_t)(half ? y / 2 : y) * W + (half ? x / 2 : x)]; const uint8_t *p = from + ((size_t)y * w + x) * bytes; for (int k = 0; k < bytes; k++) { int v = k == 3 && !j.alpha ? 255 : c >> (8 * k) & 255; if (back) back[((size_t)y * w + x) * bytes + k] = v; if (k < 3) { double e = (v - p[k]) * (bytes == 4 ? p[3] / 255.0 : 1); miss += e * e; } } }
    return (int)(miss * 1000 / ((double)w * h * std::min(bytes, 3)));
}
