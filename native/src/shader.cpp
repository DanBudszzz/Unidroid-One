// Turns the Direct3D programs of a Windows Unity build into the OpenGL ES text the Android engine compiles.
// The hard part, reading the bytecode, is HLSLcc: the converter Unity itself uses for its Android builds. It needs the
// names of all inputs, which Unity cuts out of the program and keeps beside it; they are put back here first.
//
// translate() takes one little-endian block (see ShaderTranslator.kt): language, stage count and per stage its kind,
// bytecode, constant groups and resources. Pixel first: it decides how the values between the stages are blended.
#include "hlslcc.h"
#include <cstdint>
#include <csetjmp>
#include <csignal>
#include <cstring>
#include <mutex>
#include <dlfcn.h>
#include <set>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
typedef std::vector<uint8_t> Bytes;

struct Reader {
    const uint8_t *p, *e;
    void need(size_t n) const { if ((size_t)(e - p) < n) throw std::runtime_error("cut short"); }
    int32_t i() { need(4); int32_t v; memcpy(&v, p, 4); p += 4; return v; }
    int count() { int v = i(); if (v < 0 || v > (e - p) / 4) throw std::runtime_error("bad count"); return v; }
    Bytes bytes() { int n = i(); if (n < 0) throw std::runtime_error("bad length"); need(n); Bytes b(p, p + n); p += n; return b; }
    std::string s() { Bytes b = bytes(); return std::string(b.begin(), b.end()); }
};
struct Writer {
    Bytes b;
    void i(int32_t v) { uint8_t t[4]; memcpy(t, &v, 4); b.insert(b.end(), t, t + 4); }
    void s(const std::string &v) { i((int32_t)v.size()); b.insert(b.end(), v.begin(), v.end()); }
};

struct Var { std::string name; int type, rows, cols, matrix, array, offset; };
struct Struct { std::string name; int offset, array, size; std::vector<Var> vars; };
struct Group { std::string name; int slot, size; std::vector<Var> vars; std::vector<Struct> structs; };
struct Texture { std::string name; int slot, sampler, dim, ms; };
struct Buffer { std::string name; int slot, writable; };
struct Stage { int kind; Bytes code; std::vector<Group> groups; std::vector<Texture> textures; std::vector<Buffer> buffers; };

Var var(Reader &r) { Var v; v.name = r.s(); v.type = r.i(); v.rows = r.i(); v.cols = r.i(); v.matrix = r.i(); v.array = r.i(); v.offset = r.i(); return v; }
Stage stage(Reader &r) {
    Stage s; s.kind = r.i(); s.code = r.bytes();
    for (int n = r.count(); n-- > 0;) {
        Group g; g.name = r.s(); g.slot = r.i(); g.size = r.i();
        for (int k = r.count(); k-- > 0;) g.vars.push_back(var(r));
        for (int k = r.count(); k-- > 0;) {
            Struct t; t.name = r.s(); t.offset = r.i(); t.array = r.i(); t.size = r.i();
            for (int m = r.count(); m-- > 0;) t.vars.push_back(var(r));
            g.structs.push_back(t);
        }
        s.groups.push_back(g);
    }
    for (int n = r.count(); n-- > 0;) { Texture t; t.name = r.s(); t.slot = r.i(); t.sampler = r.i(); t.dim = r.i(); t.ms = r.i(); s.textures.push_back(t); }
    for (int n = r.count(); n-- > 0;) { Buffer b; b.name = r.s(); b.slot = r.i(); b.writable = r.i(); s.buffers.push_back(b); }
    return s;
}

/** What the bytecode itself declares: every register it reads must have a name. */
struct Declared { int reg, kind, a, b; };   // kind: 0 constants (a = size), 1 sampler (a = compares), 2 texture (a = shape, b = value type), 3 structured (a = stride), 4 raw, 5.. writable
struct Code { int major, minor; std::vector<Declared> decl; };

uint32_t word(const Bytes &b, size_t at) { if (at + 4 > b.size()) throw std::runtime_error("program cut short"); uint32_t v; memcpy(&v, &b[at], 4); return v; }

Code scan(const Bytes &c) {
    if (c.size() < 32 || memcmp(&c[0], "DXBC", 4)) throw std::runtime_error("not a Direct3D 10/11 program");
    Code o; o.major = 0; uint32_t n = word(c, 28);
    for (uint32_t k = 0; k < n; k++) {
        size_t at = word(c, 32 + 4 * k); uint32_t cc = word(c, at);
        if (cc != 0x52444853 && cc != 0x58454853) continue;                                    // SHDR, SHEX
        size_t p = at + 8, len = word(c, p + 4), end = p + len * 4; uint32_t version = word(c, p);
        if (end > c.size()) throw std::runtime_error("program cut short");
        o.major = (version >> 4) & 15; o.minor = version & 15; p += 8;
        while (p < end) {
            uint32_t t = word(c, p), op = t & 0x7FF, l = op == 53 ? word(c, p + 4) : (t >> 24) & 0x7F;
            if (l == 0 || p + l * 4 > end) throw std::runtime_error("bad instruction");
            size_t q = p + 4; for (uint32_t x = op == 53 ? 0 : t; x & 0x80000000u; q += 4) x = word(c, q);     // longer opcodes
            // operand token, then its register number
            if (op == 0x58 || op == 0x59 || op == 0x5A || (op >= 0x9C && op <= 0x9E) || op == 0xA1 || op == 0xA2) {
                Declared d; d.reg = (int)word(c, q + 4); d.a = d.b = 0;
                if (op == 0x59) { d.kind = 0; d.a = (int)word(c, q + 8); }
                else if (op == 0x5A) { d.kind = 1; d.a = (t >> 11) & 15; }
                else if (op == 0x58) { d.kind = 2; d.a = (t >> 11) & 31; d.b = (int)(word(c, q + 8) & 15); }
                else if (op == 0xA2) { d.kind = 3; d.a = (int)word(c, q + 8); }
                else if (op == 0xA1) d.kind = 4;
                else if (op == 0x9E) { d.kind = 7; d.a = (int)word(c, q + 8); }
                else if (op == 0x9D) d.kind = 6;
                else { d.kind = 5; d.a = (t >> 11) & 31; d.b = (int)(word(c, q + 8) & 15); }
                o.decl.push_back(d);
            }
            p += l * 4;
        }
    }
    if (!o.major) throw std::runtime_error("no code in the program");
    return o;
}

const char *const UNNAMED = "unnamed_value";

/** The table of names ("RDEF") the way Microsoft's compiler writes it. */
struct Table {
    Bytes b; int major;
    size_t room(size_t n) { while (b.size() & 3) b.push_back(0); size_t at = b.size(); b.resize(at + n); return at; }
    void put(size_t at, uint32_t v) { memcpy(&b[at], &v, 4); }
    uint32_t text(const std::string &s) { size_t at = room(s.size() + 1); memcpy(&b[at], s.data(), s.size()); return (uint32_t)at; }
    static uint32_t length(const Var &v) {
        int one = v.matrix ? 16 * v.cols : 4 * v.cols;
        return v.array > 1 ? (uint32_t)((v.matrix ? one : 16) * (v.array - 1) + one) : (uint32_t)one;
    }
    uint32_t type(const Var &v) {
        static const int kinds[] = { 3, 2, 1, 3, 2, 19 };                                      // Unity's float int bool half short uint
        size_t at = room(16); uint16_t t[6] = { (uint16_t)(v.matrix ? 3 : v.cols * v.rows == 1 ? 0 : 1),
            (uint16_t)kinds[v.type >= 0 && v.type < 6 ? v.type : 0], (uint16_t)v.rows, (uint16_t)v.cols, (uint16_t)(v.array > 0 ? v.array : 0), 0 };
        memcpy(&b[at], t, 12); return (uint32_t)at;
    }
    uint32_t type(const Struct &s) {
        size_t at = room(16), list = room(12 * s.vars.size());
        uint16_t t[6] = { 5, 0, 1, (uint16_t)(s.size / 4), (uint16_t)(s.array > 0 ? s.array : 0), (uint16_t)s.vars.size() };
        memcpy(&b[at], t, 12); put(at + 12, (uint32_t)list);
        for (size_t k = 0; k < s.vars.size(); k++) { uint32_t n = text(s.vars[k].name), y = type(s.vars[k]); put(list + 12 * k, n); put(list + 12 * k + 4, y); put(list + 12 * k + 8, (uint32_t)s.vars[k].offset); }
        return (uint32_t)at;
    }
};

/** Values the program may read but the game's data doesn't name get a name of ours: the converter can't stand a place without one. */
void gaps(Group &g) {
    if (g.size <= 0 || g.size > 65536 + 64) { if (g.size > 0) throw std::runtime_error("too many constants"); return; }
    std::vector<bool> named((size_t)(g.size + 15) / 16 * 4);
    auto mark = [&](long at, long n) { for (long k = at / 4; k < (at + n + 3) / 4; k++) if (k >= 0 && k < (long)named.size()) named[(size_t)k] = true; };
    for (const Var &v : g.vars) mark(v.offset, (long)Table::length(v));
    for (const Struct &v : g.structs) mark(v.offset, (long)v.size * (v.array > 0 ? v.array : 1));
    for (size_t k = 0; k < named.size();) {
        if (named[k]) { k++; continue; }
        size_t e = k; while (e < named.size() && !named[e] && e / 4 == k / 4) e++;
        Var v = { UNNAMED + std::to_string(g.slot) + "_" + std::to_string(k), 0, 1, (int)(e - k), 0, 0, (int)(4 * k) }; g.vars.push_back(v); k = e;
    }
}

Bytes names(const Stage &s, const Code &c) {
    struct Bind { std::string name; int type, ret, dim, samples, slot; };
    std::vector<Bind> binds; std::vector<Group> groups; std::set<int> seen[5];
    std::set<std::string> taken;
    auto free = [&](std::string n) { while (!taken.insert(n).second) n += "_"; return n; };
    for (const Declared &d : c.decl) {
        int space = d.kind == 0 ? 0 : d.kind == 1 ? 1 : d.kind < 5 ? 2 : 3; if (!seen[space].insert(d.reg).second) continue;
        std::string id = std::to_string(d.reg);
        if (d.kind == 0) {
            const Group *g = nullptr; for (const Group &x : s.groups) if (x.slot == d.reg) g = &x;
            Group n; if (g) n = *g; else { n.name = "unnamed_constants" + id; n.slot = d.reg; n.size = d.a * 16; Var v = { UNNAMED + id, 0, 1, 4, 0, d.a, 0 }; n.vars.push_back(v); }
            n.name = free(n.name); if (n.size < d.a * 16) n.size = d.a * 16; gaps(n); groups.push_back(n); Bind b = { n.name, 0, 0, 0, 0, d.reg }; binds.push_back(b);
        } else if (d.kind == 1) {
            std::string n = "sampler_unnamed" + id; for (const Texture &t : s.textures) if (t.sampler == d.reg) { n = "sampler" + t.name; break; }
            Bind b = { free(n), 3, 0, 0, 0, d.reg }; binds.push_back(b);
        } else {
            std::string n = "unnamed_" + std::string(space == 2 ? "t" : "u") + id;
            for (const Texture &t : s.textures) if (space == 2 && t.slot == d.reg) n = t.name;
            for (const Buffer &t : s.buffers) if (t.slot == d.reg && (t.writable != 0) == (space == 3)) n = t.name;
            // Shapes in the bytecode: 1 buffer, 2 1D, 3 2D, 4 2D multisampled, 5 3D, 6 cube, 7 1D array, 8 2D array, 9 multisampled array, 10 cube array
            static const int shape[] = { 0, 1, 2, 4, 6, 8, 9, 3, 5, 7, 10 };
            static const int type[] = { 0, 0, 2, 5, 7, 4, 8, 6 };
            Bind b = { free(n), type[d.kind], d.b, d.kind == 2 || d.kind == 5 ? (d.a < 11 ? shape[d.a] : 0) : 1, d.kind == 3 || d.kind == 7 ? d.a : -1, d.reg }; binds.push_back(b);
            if (d.kind == 3 || d.kind == 7) { Group n; n.name = b.name; n.slot = d.reg; n.size = d.a; groups.push_back(n); }   // the size of one element
        }
    }
    Table t; t.major = c.major; t.room(24); size_t rb = t.room(32 * binds.size()), cb = t.room(24 * groups.size());
    t.put(0, (uint32_t)groups.size()); t.put(4, (uint32_t)cb); t.put(8, (uint32_t)binds.size()); t.put(12, (uint32_t)rb);
    for (size_t k = 0; k < binds.size(); k++) {
        const Bind &b = binds[k]; uint32_t v[8] = { t.text(b.name), (uint32_t)b.type, (uint32_t)b.ret, (uint32_t)b.dim, (uint32_t)b.samples, (uint32_t)b.slot, 1, 0 };
        for (int j = 0; j < 8; j++) t.put(rb + 32 * k + 4 * j, v[j]);
    }
    for (size_t k = 0; k < groups.size(); k++) {
        const Group &g = groups[k]; size_t step = c.major >= 5 ? 40 : 24, n = g.vars.size() + g.structs.size(), list = t.room(step * n);
        uint32_t v[6] = { t.text(g.name), (uint32_t)n, (uint32_t)list, (uint32_t)g.size, 0, 0 };
        for (int j = 0; j < 6; j++) t.put(cb + 24 * k + 4 * j, v[j]);
        for (size_t m = 0; m < n; m++) {
            bool plain = m < g.vars.size(); const Var *x = plain ? &g.vars[m] : nullptr; const Struct *y = plain ? nullptr : &g.structs[m - g.vars.size()];
            uint32_t w[5] = { t.text(plain ? x->name : y->name), (uint32_t)(plain ? x->offset : y->offset), plain ? Table::length(*x) : (uint32_t)(y->size * (y->array > 0 ? y->array : 1)), 2, plain ? t.type(*x) : t.type(*y) };
            for (int j = 0; j < 5; j++) t.put(list + step * m + 4 * j, w[j]);
        }
    }
    t.room(0); return t.b;
}

Bytes withNames(const Stage &s) {
    Code c = scan(s.code); Bytes table = names(s, c);
    uint32_t n = word(s.code, 28); std::vector<uint32_t> at;
    for (uint32_t k = 0; k < n; k++) { uint32_t o = word(s.code, 32 + 4 * k); if (word(s.code, o) != 0x46454452) at.push_back(o); }
    Bytes out(s.code.begin(), s.code.begin() + 28); auto put = [&](uint32_t v) { uint8_t t[4]; memcpy(t, &v, 4); out.insert(out.end(), t, t + 4); };
    put((uint32_t)at.size() + 1); uint32_t next = 32 + 4 * ((uint32_t)at.size() + 1); put(next); next += 8 + (uint32_t)table.size();
    for (uint32_t o : at) { put(next); next += 8 + ((word(s.code, o + 4) + 3) & ~3u); }
    put(0x46454452); put((uint32_t)table.size()); out.insert(out.end(), table.begin(), table.end());
    for (uint32_t o : at) {
        uint32_t len = word(s.code, o + 4); if (o + 8 + (size_t)len > s.code.size()) throw std::runtime_error("program cut short");
        out.insert(out.end(), s.code.begin() + o, s.code.begin() + o + 8 + len); while (out.size() & 3) out.push_back(0);
    }
    uint32_t total = (uint32_t)out.size(); memcpy(&out[24], &total, 4); return out;
}

struct Notes : HLSLccReflection {
    Writer constants, textures, buffers; int nc = 0, nt = 0, nb = 0; std::string error;
    void OnDiagnostics(const std::string &e, int line, bool bad) override { if (bad) error += e + "\n"; }
    bool OnConstant(const std::string &name, int at, SHADER_VARIABLE_TYPE t, int rows, int cols, bool matrix, int array, bool used) override {
        if (used) { nc++; constants.s(name); constants.i(t); constants.i(rows); constants.i(cols); constants.i(matrix); constants.i(array); constants.i(at); }
        return true;
    }
    void OnTextureBinding(const std::string &name, int at, int sampler, bool ms, HLSLCC_TEX_DIMENSION dim, bool uav) override {
        nt++; textures.s(name); textures.i(at); textures.i(sampler); textures.i(dim); textures.i(ms); textures.i(uav);
    }
    void OnBufferBinding(const std::string &name, int at, bool uav) override { nb++; buffers.s(name); buffers.i(at); buffers.i(uav); }
};
}

/** Our own names are only declared as a rule: those lines go. A program that really reads one can't be shown right. */
std::string named(const std::string &text) {
    if (text.find(UNNAMED) == std::string::npos) return text;
    std::string out;
    for (size_t p = 0; p < text.size();) {
        size_t e = text.find('\n', p); e = e == std::string::npos ? text.size() : e + 1; std::string line = text.substr(p, e - p); p = e;
        size_t at = line.find(UNNAMED); if (at == std::string::npos) { out += line; continue; }
        if (line.compare(0, 7, "uniform")) throw std::runtime_error("uses values the game doesn't name");
    }
    return out;
}

/** The converter trusts its input and stops the whole app on a program it doesn't expect; here that program is only refused. */
namespace guard {
thread_local sigjmp_buf back; thread_local volatile sig_atomic_t armed = 0;
const int KINDS[] = { SIGSEGV, SIGBUS, SIGFPE, SIGABRT }; struct sigaction before[4]; std::once_flag once;
void caught(int n, siginfo_t *i, void *c) {
    if (armed) { armed = 0; siglongjmp(back, n); }
    for (int k = 0; k < 4; k++) if (KINDS[k] == n) {                                         // not ours: whoever was asked before
        if (before[k].sa_flags & SA_SIGINFO) { before[k].sa_sigaction(n, i, c); return; }
        if (before[k].sa_handler == SIG_IGN) return;
        if (before[k].sa_handler != SIG_DFL) { before[k].sa_handler(n); return; }
        signal(n, SIG_DFL); raise(n);
    }
}
void ready() {
    std::call_once(once, [] {
        // the app translates on several cores at once, and Android's allocator serves two threads side by side unless told otherwise (M_TSDS_COUNT_MAX, Android 11 and later)
        if (void *f = dlsym(RTLD_DEFAULT, "mallopt")) ((int (*)(int, int))f)(-202, 8);
        struct sigaction a; memset(&a, 0, sizeof a); a.sa_sigaction = caught; a.sa_flags = SA_SIGINFO | SA_ONSTACK; for (int k = 0; k < 4; k++) sigaction(KINDS[k], &a, &before[k]); });
}
}

/** One block in, one block out: 1, then per stage its text and the constants, textures and buffers it uses; or 0 and why not. */
Bytes translated(const uint8_t *in, size_t size) {
    Writer w;
    try {
        Reader r = { in, in + size }; int language = r.i(), n = r.count(); std::vector<Stage> stages;
        for (int k = 0; k < n; k++) stages.push_back(stage(r));
        GLSLCrossDependencyData shared; shared.SetupGLSLResourceBindingSlotsIndices();
        for (const Stage &s : stages) shared.ui32ProgramStages |= s.kind == 2 ? PS_FLAG_GEOMETRY_SHADER : s.kind == 3 ? PS_FLAG_HULL_SHADER : s.kind == 4 ? PS_FLAG_DOMAIN_SHADER : s.kind == 1 ? PS_FLAG_PIXEL_SHADER : PS_FLAG_VERTEX_SHADER;
        unsigned flags = HLSLCC_FLAG_DISABLE_GLOBALS_STRUCT | HLSLCC_FLAG_TRANSLATE_MATRICES | HLSLCC_FLAG_INOUT_APPEND_SEMANTIC_NAMES | HLSLCC_FLAG_REMOVE_UNUSED_GLOBALS | HLSLCC_FLAG_DISABLE_EXPLICIT_LOCATIONS | HLSLCC_FLAG_MOBILE_TARGET;
        if (shared.ui32ProgramStages & PS_FLAG_GEOMETRY_SHADER) flags |= HLSLCC_FLAG_GS_ENABLED;
        if (shared.ui32ProgramStages & PS_FLAG_HULL_SHADER) flags |= HLSLCC_FLAG_TESS_ENABLED;
        w.i(1); w.i((int)stages.size());
        for (const Stage &s : stages) {
            Bytes code = withNames(s); std::vector<uint32_t> aligned((code.size() + 3) / 4); memcpy(aligned.data(), code.data(), code.size());
            GlExtensions ext; memset(&ext, 0, sizeof ext); HLSLccSamplerPrecisionInfo precision; Notes notes; GLSLShader result;
            int ok = TranslateHLSLFromMem((const char *)aligned.data(), flags, language >= 310 ? LANG_ES_310 : LANG_ES_300, &ext, &shared, precision, notes, &result);
            if (!ok || result.sourceCode.empty()) throw std::runtime_error(notes.error.empty() ? "the converter gave up" : notes.error);
            std::string text = named(result.sourceCode);
            w.i(s.kind); w.s(text);
            w.i(notes.nc); w.b.insert(w.b.end(), notes.constants.b.begin(), notes.constants.b.end());
            w.i(notes.nt); w.b.insert(w.b.end(), notes.textures.b.begin(), notes.textures.b.end());
            w.i(notes.nb); w.b.insert(w.b.end(), notes.buffers.b.begin(), notes.buffers.b.end());
        }
    } catch (const std::exception &e) { w.b.clear(); w.i(0); w.s(e.what()); }
    return w.b;
}

Bytes translate(const uint8_t *in, size_t size) {
    guard::ready();
    if (sigsetjmp(guard::back, 1)) { Writer w; w.i(0); w.s("the converter can't read this program"); return w.b; }
    guard::armed = 1; Bytes o = translated(in, size); guard::armed = 0; return o;
}

#if __has_include(<jni.h>) && !defined(NO_JNI)
#include <jni.h>
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_unidroid_runtime_ShaderNative_translate(JNIEnv *env, jclass, jbyteArray in) {
    jsize n = env->GetArrayLength(in); Bytes b((size_t)n); env->GetByteArrayRegion(in, 0, n, (jbyte *)b.data());
    Bytes o = translate(b.data(), b.size());
    jbyteArray out = env->NewByteArray((jsize)o.size()); if (out) env->SetByteArrayRegion(out, 0, (jsize)o.size(), (const jbyte *)o.data()); return out;
}
#endif
/** For the checks on the phone: size of the answer, which stays valid until the next call. */
extern "C" __attribute__((visibility("default"))) size_t unidroid_translate(const uint8_t *in, size_t n, const uint8_t **out) {
    static Bytes last; last = translate(in, n); *out = last.data(); return last.size();
}
