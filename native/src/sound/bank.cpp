#include "bank.h"
namespace fmodbank {
constexpr uint32_t id4(const char (&s)[5]) { return (uint8_t)s[0] | (uint8_t)s[1] << 8 | (uint8_t)s[2] << 16 | (uint32_t)(uint8_t)s[3] << 24; }

static std::vector<Step> steps(Reader &r) {
    std::vector<Step> l; int32_t n = r.i32(); if (n <= 0) return l; size_t end = r.at + n;
    while (r.ok && r.at < end) {
        Step s; s.kind = r.u32() & 0xFF;
        if (s.kind == 0x10) s.n = r.u32(); else if (s.kind == 0x11) s.id = r.guid(); else if (s.kind == 0x20) { s.low = r.f(); s.high = r.f(); }
        else if (!(s.kind <= 3 || s.kind == 0x12 || s.kind == 0x30)) break;
        l.push_back(s);
    }
    r.at = end < r.end ? end : r.end; return l;
}
static Strip strip(Reader &r) { Strip s; r.u16(); s.volume = r.f(); s.pitch = r.f(); if (r.v >= 0x6c) s.vcas = r.guids(); return s; }
static Guid route(Reader &r) { r.u16(); Guid g = r.guid(); r.u32(); r.u32(); return g; }
static void quantity(Reader &r, int &unit, int &n) { unit = r.u32(); n = unit <= 2 ? r.i32() : 0; }

static void walk(Bank &b, Reader &r, size_t end, std::vector<std::pair<uint32_t, Guid>> &open, bool &sound, int depth) {
    const int &v = r.v;
    while (r.at + 8 <= end && r.ok) {
        size_t start = r.at; uint32_t id = r.u32();
        if ((id & 0xFF) == 0) { start++; r.at = start; id = r.u32(); }   // a filling byte
        uint32_t size = r.u32(); size_t next = start + 8 + size; if (!size) { r.at = next; continue; } if (next > end) next = end;
        size_t keep = r.end; if (id != id4("LIST")) r.end = next;
        auto top = [&](Guid &g) { if (open.empty()) return false; g = open.back().second; return true; };
        switch (id) {
            case id4("FMT "): r.v = b.version = r.i32(); break;
            case id4("BNKI"): b.id = r.guid(); break;
            case id4("LIST"): r.u32(); if (depth < 24) walk(b, r, next, open, sound, depth + 1); break;
            case id4("STDT"): if (r.u32() == 1) { Names &n = b.names; r.list([&] { uint32_t k = r.u32(), c = r.u32(); n.nodes.push_back({k, c}); }); n.ids = r.guids(); uint32_t len = r.x16(); if (r.has(len)) { n.blob.assign(r.p + r.at, r.p + r.at + len); r.at += len; }
                for (auto *w : {&n.leaf, &n.parent}) { uint32_t c = r.x16(); if (!r.has((size_t)c * 3)) break; for (uint32_t i = 0; i < c; i++, r.at += 3) w->push_back(r.p[r.at] | r.p[r.at + 1] << 8 | r.p[r.at + 2] << 16); } } break;
            case id4("STBL"): { r.u32(); b.tableBank = r.i32(); uint32_t n = r.x16(); for (uint32_t i = 0; i < n && r.ok; i++) b.keys.push_back(r.get<uint64_t>()); uint32_t c = r.x16(); if (r.has((size_t)c * 3)) for (uint32_t i = 0; i < c; i++, r.at += 3) b.places.push_back(r.p[r.at] | r.p[r.at + 1] << 8 | r.p[r.at + 2] << 16); break; }
            case id4("SNDH"): r.list([&] { uint32_t o = r.u32(), l = r.u32(); b.sounds.push_back({o, l}); }); break;
            case id4("SND "): sound = true; break;
            case id4("HASH"): r.list([&] { Guid g = r.guid(); b.hashes[g] = r.u32(); }); break;
            case id4("IBSB"): case id4("GBSB"): case id4("RBSB"): case id4("MBSB"): case id4("PTRB"): { Bus x; x.kind = id; x.id = r.guid(); if (id != id4("MBSB") && r.at + 26 <= next) x.to = route(r); open.push_back({id, x.id}); b.buses[x.id] = x; break; }
            case id4("BUS "): { Guid g; if (!top(g)) break; auto it = b.buses.find(g); if (it == b.buses.end()) break; Bus &x = it->second; if (v >= 0x8c) r.u32(); else r.u8(); r.u32(); x.before = r.guids(); x.after = r.guids(); x.strip = strip(r); if (v >= 0x42) x.most = r.i32(); open.pop_back(); break; }
            case id4("BEFB"): case id4("PEFB"): { Effect e; e.kind = id; e.id = r.guid(); if (v < 0x5b) r.u32(); if (id == id4("BEFB")) e.type = r.u32(); else e.plugin = r.text(); open.push_back({id, e.id}); b.effects[e.id] = e; break; }
            case id4("PMEF"): { Guid g; if (!top(g)) break; auto it = b.effects.find(g); if (it != b.effects.end()) for (int32_t n = r.i32(), i = 0; i < n && i < 256 && r.ok; i++) { int t = r.i32(); if (t <= 1) { float x; if (t == 0) x = r.f(); else x = (float)r.i32(); it->second.values.push_back({t, x}); } else if (t == 2) it->second.values.push_back({t, (float)r.u8()}); else { r.at += r.x16(); it->second.values.push_back({t, 0}); } } break; }
            case id4("SEFB"): { Effect e; e.kind = id; e.id = r.guid(); if (v < 0x5b) r.u32(); e.to = r.guid(); e.level = r.f(); open.push_back({id, e.id}); b.effects[e.id] = e; break; }
            case id4("SCEF"): case id4("SSEF"): { Effect e; e.kind = id; e.id = r.guid(); open.push_back({id, e.id}); b.effects[e.id] = e; break; }
            case id4("EFFB"): { Guid g; if (!top(g)) break; auto it = b.effects.find(g); if (it != b.effects.end()) { it->second.flags = r.u32(); it->second.wet = r.f(); } open.pop_back(); break; }
            case id4("SPIB"): { Instrument i; i.kind = id; i.id = r.guid(); i.spawnMost = r.i32(); i.spawn = r.i32(); i.spawnLow = r.f(); i.spawnHigh = r.f(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("MUIB"): { Instrument i; i.kind = id; i.id = r.guid(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("PLST"): { Guid g; if (!top(g)) break; Instrument &i = b.instruments[g]; i.play = r.i32(); i.select = r.i32(); r.list([&] { Guid e = r.guid(); float w = r.f(); i.list.push_back({e, w}); }); break; }
            case id4("PRIB"): { Instrument i; i.kind = id; i.id = r.guid(); i.name = r.text(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("CMDB"): { Instrument i; i.kind = id; i.id = r.guid(); i.command = r.u32(); i.event = r.guid(); if (v >= 0x80) i.value = r.f(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("WAIB"): { Instrument i; i.kind = id; i.id = r.guid(); if (v < 0x46) r.u32(); i.wave = r.guid(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("EVIB"): { Instrument i; i.kind = id; i.id = r.guid(); i.event = r.guid(); i.intensity = r.f(); r.list([&] { r.u32(); Guid g = r.guid(); float x = r.f(); i.stubs.push_back({g, x}); }); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("SLNB"): { Instrument i; i.kind = id; i.id = r.guid(); i.duration = r.f(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("EFIB"): { Instrument i; i.kind = id; i.id = r.guid(); i.event = r.guid(); open.push_back({id, i.id}); b.instruments[i.id] = i; break; }
            case id4("INST"): {
                Guid g; if (!top(g)) break; Instrument &i = b.instruments[g]; i.timeline = r.guid(); i.volume = r.f(); i.pitch = r.f(); i.loops = r.i32(); i.flags = v >= 0x82 ? r.i32() : r.u8(); r.f(); i.chance = r.f(); i.delayLow = r.f(); i.delayHigh = r.f(); quantity(r, i.unit, i.quantity);
                i.control = r.guid(); i.autoPitch = r.f(); i.seek = r.f(); i.most = r.i32(); i.to = route(r); if (v >= 0x35) r.i32(); if (v >= 0x47) i.trim = r.u32(); if (v >= 0x48) i.seekPart = r.f(); if (v >= 0x50) r.f(); if (v >= 0x82) i.when = steps(r); open.pop_back(); break; }
            case id4("TRNB"): {
                Transition t; t.id = r.guid(); t.to = r.guid(); t.start = r.u32(); t.end = r.u32(); auto range = [&] { Range x; x.param = r.guid(); x.low = r.f(); x.high = r.f(); if (x.param) t.ranges.push_back(x); };
                if (v < 0x43) range(); else if (v < 0x82) r.list(range); else t.when = steps(r); quantity(r, t.unit, t.quantity); t.chance = r.f(); t.flags = r.u32(); open.push_back({id, t.id}); b.transitions[t.id] = t; break; }
            case id4("TRTL"): { Guid g; if (!top(g)) break; b.transitions[g].length = r.u32(); open.pop_back(); break; }
            case id4("PROP"): { Property x; x.index = r.u32(); r.u32(); x.mapping = r.guid(); x.controllers = r.guids(); x.modulators = r.guids(); b.properties.push_back(x); break; }
            case id4("EVTB"): {
                Event e; e.id = r.guid(); e.snapshot = r.guid(); e.timeline = r.guid(); e.input = r.guid(); e.master = r.guid(); e.most = r.i32(); e.priority = r.i32(); e.behavior = r.u8(); r.i32(); e.layouts = r.guids(); if (v < 0x3C) r.u16();
                r.sized([&] { std::string s = r.text(); float x = r.f(); e.numbers.push_back({s, x}); }); r.sized([&] { std::string s = r.text(), x = r.text(); e.texts.push_back({s, x}); });
                if (v >= 0x30) e.doppler = r.f(); if (v >= 0x34) e.behavior = r.i32(); if (v >= 0x4e) e.cooldown = r.f(); if (v >= 0x61) e.flags = r.u32(); if (v >= 0x6b) e.tracks = r.guids(); if (v >= 0x76) r.list([&] { e.ids.push_back(r.get<uint64_t>()); });
                if (v >= 0x83) e.direct = r.guids(); if (v >= 0x89) { e.near = r.f(); e.far = r.f(); } b.events[e.id] = e; break; }
            case id4("MODB"): case id4("MODU"): {
                Modulator m; if (v >= 0x55) r.u16(); m.id = r.guid(); m.owner = r.guid(); m.property = r.i32(); m.type = r.i32(); if (v < 0x55) r.u16(); else m.kind = r.i32(); if (v >= 0x90) r.i32();
                if (m.type == 0) for (int i = 0; i < (v >= 0x74 ? 11 : 10); i++) m.a[i] = r.f(); else if (m.type == 1) { m.a[0] = r.f(); if (v < 0x55) m.a[1] = r.f(); } else if (m.type == 3) { m.shape = r.u32(); m.flags = r.u32(); for (int i = 0; i < 4; i++) m.a[i] = r.f(); } else if (m.type == 4) { m.flags = r.u32(); m.a[0] = r.f(); m.a[1] = r.f(); }
                b.modulators[m.id] = m; break; }
            case id4("PRMB"): {
                Param p; p.id = r.guid(); if (v >= 0x70) p.flags = r.u32(); else r.u8(); p.type = r.u32(); p.name = r.text(); p.low = r.f(); p.high = r.f(); p.first = r.f(); p.speed = r.f(); if (v < 0x8f) p.up = r.f(); if (v < 0x70) r.u8(); if (v < 0x60) r.guids(); if (v > 0x52 && v <= 0x8e) p.down = r.f(); if (v > 0x52 && v <= 0x6f) r.u8();
                if (v >= 0x8b) r.sized([&] { p.labels.push_back(r.text()); }); b.params[p.id] = p; break; }
            case id4("PMLB"): {
                Layout l; l.id = r.guid(); l.param = r.guid(); if (v < 0x6d) r.guid(); if (v >= 0x82) { l.instruments = r.guids(); l.flags = r.u32(); } else if (v >= 0x6a) { r.list([&] { Layout::T t; t.what = r.guid(); t.low = r.f(); t.high = r.f(); t.with = r.u8(); l.boxes.push_back(t); }); l.flags = r.u32(); }
                else r.list([&] { Layout::T t; t.what = r.guid(); t.low = r.f(); t.high = t.low + r.f(); t.with = true; l.boxes.push_back(t); }); b.layouts[l.id] = l; break; }
            case id4("WAV "): { Guid g = r.guid(); r.u16(); Wave w; w.bank = r.i32(); w.sub = r.i32(); if (v >= 0x46) w.loading = r.u32(); b.waves[g] = w; break; }
            case id4("TLNB"): {
                Guid g = r.guid(); if (v < 0x6d) r.guid(); Timeline t; auto box = [&](std::vector<Box> &l) { r.list([&] { Box x; x.what = r.guid(); x.start = r.u32(); x.length = r.u32(); l.push_back(x); }); }; box(t.free); box(t.locked);
                if (v < 0x84) r.list([&] { t.sustain.push_back({r.u32(), {}}); }); else r.sized([&] { uint32_t at = r.u32(); t.sustain.push_back({at, steps(r)}); });
                r.sized([&] { Marker m; m.id = r.guid(); m.at = r.u32(); m.name = r.text(); if (v >= 0x79) m.length = r.u32(); t.markers.push_back(m); }); r.list([&] { Tempo m; r.guid(); m.upper = r.i32(); m.lower = r.i32(); m.at = r.u32(); m.bpm = r.f(); t.tempo.push_back(m); }); b.timelines[g] = t; break; }
            case id4("SNAB"): { Snapshot s; s.id = r.guid(); s.priority = r.i32(); r.list([&] { Shot x; x.what = r.guid(); x.entry = r.u32(); x.target = r.u32(); x.value = r.f(); s.list.push_back(x); }); s.blend = r.u8(); s.method = r.u32(); s.intensity = r.f(); b.snapshots[s.id] = s; break; }
            case id4("VCA "): case id4("VCAB"): { Vca c; c.id = r.guid(); c.strips = r.guids(); c.strip = strip(r); b.vcas[c.id] = c; break; }
            case id4("CURV"): { Curve c; c.id = r.guid(); c.owner = r.guid(); r.list([&] { c.points.push_back(r.get<Point>()); }); b.curves[c.id] = c; break; }
            case id4("CTRL"): { Controller c; c.id = r.guid(); c.owner = r.guid(); if (v < 0x5a) r.guid(); c.curve = r.guid(); c.property = r.i32(); b.controllers[c.id] = c; break; }
            case id4("MAP "): { Guid g = r.guid(); auto &m = b.mappings[g]; r.list([&] { float x = r.f(), y = r.f(); m.push_back({x, y}); }); break; }
            default: break;
        }
        r.end = keep; r.ok = true; if (sound && id != id4("SND ")) return; r.at = next;
    }
}
bool Bank::read(const uint8_t *p, size_t size) {
    if (size < 12 || memcmp(p, "RIFF", 4) || memcmp(p + 8, "FEV ", 4)) return false;
    Reader r{p, 12, size}; std::vector<std::pair<uint32_t, Guid>> open; bool sound = false; walk(*this, r, size, open, sound, 0); return version > 0;
}
std::string name(const Names &n, size_t i) {
    std::string s; if (i >= n.leaf.size()) return s; uint32_t at = n.leaf[i]; std::vector<uint32_t> parts;
    for (int k = 0; at != 0xFFFFFF && at < n.nodes.size() && k < 4096; k++) { uint32_t o = n.nodes[at].first & 0xFFFFFF; if (o != 0xFFFFFF && o < n.blob.size()) parts.push_back(o); if (at >= n.parent.size()) break; at = n.parent[at]; }
    for (size_t k = parts.size(); k--;) for (size_t o = parts[k]; o < n.blob.size() && n.blob[o]; o++) s += (char)n.blob[o];
    return s;
}
}
