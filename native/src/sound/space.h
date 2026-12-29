// space.h : how loud, and how far left or right, something is heard; the same for all three sound systems
#pragma once
#include "mixer.h"
#include <algorithm>
#include <cmath>
namespace sound {
struct Vec { float x = 0, y = 0, z = 0; };
inline Vec operator-(Vec a, Vec b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; } inline float dot(Vec a, Vec b) { return a.x * b.x + a.y * b.y + a.z * b.z; } inline Vec cross(Vec a, Vec b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
struct Place { Vec at, speed, ahead{0, 0, 1}, up{0, 1, 0}; };
struct Heard { float gain = 1, side = 0, distance = 0; };   // `side`: -1 left, 1 right
enum Fall { SQUARED = 0, LINEAR = 1, INVERSE = 2, TAPERED = 3 };
/// From `near` on it gets softer, at `far` it is gone (INVERSE: never quite).
inline Heard hear(const Place &ear, Vec at, float near, float far, int fall) {
    Heard h; Vec to = at - ear.at; float d = sqrtf(dot(to, to)), a = 1; h.distance = d;
    if (d > near) { float l = far > near ? std::clamp(1 - (d - near) / (far - near), 0.f, 1.f) : 0; switch (fall) { case INVERSE: a = near / d; break; case TAPERED: a = std::min(near / d, l * l); break; case SQUARED: a = l * l; break; default: a = l; } } h.gain = a;
    Vec r = cross(ear.up, ear.ahead); float len = sqrtf(dot(r, r)); h.side = d > .001f && len > 0 ? std::clamp(dot(to, r) / (d * len), -1.f, 1.f) * std::min(1.f, d / std::max(near, .01f)) : 0;
    return h;
}
/// Sets a voice's loudness from there: equally strong wherever a sound with one channel is; one with two moves towards the side as a whole.
inline void aim(Voice &v, float g, const Heard &h) {
    float l = sqrtf((1 - h.side) / 2), r = sqrtf((1 + h.side) / 2); if (v.about().channels == 1) { v.gain[0][0] = g * l; v.gain[0][1] = g * r; return; }
    l = std::min(1.f, l * 1.41421356f); r = std::min(1.f, r * 1.41421356f); float m = fabsf(h.side) * .5f; v.gain[0][0] = g * l * (1 - m); v.gain[1][0] = g * l * m; v.gain[1][1] = g * r * (1 - m); v.gain[0][1] = g * r * m;
}
}
