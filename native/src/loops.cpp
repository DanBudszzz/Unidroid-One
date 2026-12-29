// Machine code for the loops in a game's own code. The engine reads a game's code instruction by instruction; for a loop over every
// byte of a file that is some fifty times too slow. PcLoops.cs in the engine bridge writes down the functions that are nothing but
// arithmetic in a loop; here each becomes ARM64 code the first time the game calls it. Only sizes and places come from the engine.
//
// A function that fails (an index too large, nothing where an object should be) says so in state[0] and returns, all callers return
// too, and the game's own code throws the exception it would have thrown.
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <link.h>
#include <mutex>
#include <string>
#include <vector>

#if defined(__aarch64__)
namespace {
enum Kind { VOID, I1, U1, I2, U2, I4, U4, I8, U8, R4, R8, REF, PTR, STRUCT };
enum Fault { FINE, NOT_READY, NEVER, NOTHING_THERE, OUT_OF_RANGE, BY_ZERO, TOO_LARGE, WRONG, THROWN, FIRST_THROW = 16 };

struct Ins { int op; int64_t a; };
struct Func { std::string name; int args = 0; std::vector<int> types, more, tokens, calls, throws; std::vector<Ins> code; void *at = nullptr; int state = 0; };
struct Token { int kind; int64_t value = 0, handle = 0; bool known = false; };
struct Unit { std::vector<Token> tokens; std::vector<Func> funcs; std::vector<int> roots; std::vector<void *> entries; };
std::vector<Unit *> units; std::mutex making;
struct Made { uintptr_t from, to; const char *name; }; Made places[4096]; int made = 0;   // which code belongs to which function, for watch.cpp

// ---- the engine ----
/// A function of a library that is loaded already, also when Android keeps the two apart.
struct Loaded { const char *name; const ElfW(Sym) *syms = nullptr; const char *text = nullptr; const uint32_t *hash = nullptr; uintptr_t base = 0; };
int look(dl_phdr_info *i, size_t, void *to) {
    auto &l = *(Loaded *)to; const char *n = i->dlpi_name ? strrchr(i->dlpi_name, '/') : nullptr; if (strcmp(n ? n + 1 : i->dlpi_name ? i->dlpi_name : "", l.name)) return 0;
    for (int k = 0; k < i->dlpi_phnum; k++) if (i->dlpi_phdr[k].p_type == PT_DYNAMIC) for (auto *d = (const ElfW(Dyn) *)(i->dlpi_addr + i->dlpi_phdr[k].p_vaddr); d->d_tag; d++) {
        auto at = i->dlpi_addr + d->d_un.d_ptr; if (d->d_tag == DT_SYMTAB) l.syms = (decltype(l.syms))at; else if (d->d_tag == DT_STRTAB) l.text = (const char *)at; else if (d->d_tag == DT_GNU_HASH) l.hash = (const uint32_t *)at; }
    l.base = i->dlpi_addr; return l.syms && l.text && l.hash;
}
void *find(const Loaded &l, const char *name) {
    uint32_t h = 5381; for (const char *c = name; *c; c++) h = h * 33 + (uint8_t)*c; const uint32_t *t = l.hash, buckets = t[0], first = t[1], bloom = t[2]; const uint32_t *b = t + 4 + bloom * 2, *chain = b + buckets;
    uint32_t n = b[h % buckets]; if (n < first) return nullptr; for (;; n++) { uint32_t x = chain[n - first]; if ((x | 1) == (h | 1) && !strcmp(l.text + l.syms[n].st_name, name) && l.syms[n].st_shndx) return (void *)(l.base + l.syms[n].st_value); if (x & 1) return nullptr; }
}
struct Engine {
    bool raw = false;   // a test without the engine: the handles are the sizes and places themselves
    int length = 24, data = 32, text = 16, letters = 20, head = 16;
    uint32_t (*field_get_offset)(void *) = nullptr; void *(*field_get_parent)(void *) = nullptr; void *(*class_get_static_field_data)(void *) = nullptr;
    bool (*class_is_valuetype)(void *) = nullptr; int32_t (*class_value_size)(void *, uint32_t *) = nullptr; void *(*class_from_type)(void *) = nullptr;
    void *(*array_new)(void *, uintptr_t) = nullptr; int (*array_element_size)(void *) = nullptr; void (*wbarrier)(void *, void **, void *) = nullptr;
    void *(*class_get_element_class)(void *) = nullptr; void *(*class_get_parent)(void *) = nullptr; const void *(*class_get_methods)(void *, void **) = nullptr; const char *(*method_get_name)(const void *) = nullptr;
    uint32_t (*method_get_param_count)(const void *) = nullptr; const void *(*method_get_param)(const void *, uint32_t) = nullptr; int (*type_get_type)(const void *) = nullptr; void *(*runtime_invoke)(const void *, void *, void **, void **) = nullptr; bool (*class_has_references)(void *) = nullptr;
    bool ready() {
        if (raw || array_new) return true;
        Loaded h{"libil2cpp.so"}; if (!dl_iterate_phdr(look, &h)) return false;
#define OF(x) x = (decltype(x))find(h, "il2cpp_" #x)
        OF(field_get_offset); OF(field_get_parent); OF(class_get_static_field_data); OF(class_is_valuetype); OF(class_value_size); OF(class_from_type); OF(array_element_size); OF(class_get_element_class); OF(class_get_parent); OF(class_get_methods); OF(method_get_name); OF(method_get_param_count); OF(method_get_param); OF(type_get_type); OF(runtime_invoke); OF(class_has_references);
        wbarrier = (decltype(wbarrier))find(h, "il2cpp_gc_wbarrier_set_field");
        if (auto f = (uint32_t (*)())find(h, "il2cpp_offset_of_array_length_in_array_object_header")) length = f();
        if (auto f = (uint32_t (*)())find(h, "il2cpp_array_object_header_size")) data = f();
        auto a = (decltype(array_new))find(h, "il2cpp_array_new");
        if (!field_get_offset || !field_get_parent || !class_get_static_field_data || !class_is_valuetype || !class_value_size || !class_from_type || !array_element_size || !class_get_element_class || !wbarrier || !class_get_parent || !class_get_methods || !method_get_name || !method_get_param_count || !method_get_param || !type_get_type || !runtime_invoke || !class_has_references) return false;
        array_new = a; return a != nullptr;
    }
} engine;

bool resolve(Token &t, int64_t handle) {
    if (t.known) return true;
    if (engine.raw) { t.value = handle; return t.known = true; }
    t.handle = handle; if (!handle) return false;
    switch (t.kind) {
        case 0: { uint32_t align = 0; void *c = engine.class_from_type((void *)handle); if (!c) return false; t.value = engine.class_value_size(c, &align); break; }
        case 1: t.value = (int64_t)engine.class_from_type((void *)handle); if (!t.value) return false; break;
        case 2: t.value = (int64_t)engine.field_get_offset((void *)handle) - (engine.class_is_valuetype(engine.field_get_parent((void *)handle)) ? engine.head : 0); if (t.value < 0 || t.value > 1 << 20) return false; break;
        case 3: { auto s = (int64_t)engine.class_get_static_field_data(engine.field_get_parent((void *)handle)); if (!s) return false; t.value = s + engine.field_get_offset((void *)handle); break; }
    }
    return t.known = true;
}

// ---- what machine code asks for by a call ----
extern "C" {
static void *loop_new(int64_t klass, int64_t n, int64_t *state) { if (n < 0 || n > 0x7fffffff) { state[0] = TOO_LARGE; return nullptr; } return engine.array_new((void *)klass, (uintptr_t)n); }
static void loop_keep(void *o, void **at, void *v) { if (engine.wbarrier) engine.wbarrier(o, at, v); else *at = v; }
static int bytes(void *a) { return engine.array_element_size(*(void **)a); }
static int64_t count(void *a) { return *(int32_t *)((char *)a + engine.length); }
/// Array.Copy itself, for lists of objects and for two different kinds of list.
static void whole(char *a, int32_t i, char *b, int32_t j, int32_t n, int64_t *state) {
    static const void *copy = nullptr; void *it = nullptr; void *k = engine.class_get_parent(*(void **)a);
    if (!copy) while (const void *m = engine.class_get_methods(k, &it)) if (!strcmp(engine.method_get_name(m), "Copy") && engine.method_get_param_count(m) == 5 && engine.type_get_type(engine.method_get_param(m, 1)) == 8) { copy = m; break; }
    if (!copy) { state[0] = WRONG; return; } void *args[] = {a, &i, b, &j, &n}, *thrown = nullptr; engine.runtime_invoke(copy, nullptr, args, &thrown);
    if (thrown) { state[0] = THROWN; state[2] = (int64_t)thrown; }
}
static bool numbers(void *klass) { if (engine.raw) return true; void *e = engine.class_get_element_class(klass); return engine.class_is_valuetype(e) && !engine.class_has_references(e); }
static void loop_blocks(char *a, int32_t i, char *b, int32_t j, int32_t n, int64_t *state) {
    if (!a || !b) { state[0] = NOTHING_THERE; return; }
    if (i < 0 || j < 0 || n < 0 || (int64_t)i + n > count(a) * bytes(a) || (int64_t)j + n > count(b) * bytes(b)) { state[0] = WRONG; return; }
    memmove(b + engine.data + j, a + engine.data + i, n);
}
static void loop_copy(char *a, int32_t i, char *b, int32_t j, int32_t n, int64_t *state) {
    if (!a || !b) { state[0] = NOTHING_THERE; return; }
    if (*(void **)a != *(void **)b || !numbers(*(void **)a)) { whole(a, i, b, j, n, state); return; }
    if (i < 0 || j < 0 || n < 0 || (int64_t)i + n > count(a) || (int64_t)j + n > count(b)) { state[0] = WRONG; return; }
    int s = bytes(a); memmove(b + engine.data + (int64_t)j * s, a + engine.data + (int64_t)i * s, (size_t)n * s);
}
static void loop_clear(char *a, int32_t i, int32_t n, int64_t *state) {
    if (!a) { state[0] = NOTHING_THERE; return; } if (i < 0 || n < 0 || (int64_t)i + n > count(a)) { state[0] = OUT_OF_RANGE; return; }
    int s = bytes(a); memset(a + engine.data + (int64_t)i * s, 0, (size_t)n * s);
}
}

// ---- ARM64 ----
struct No { const char *why; };
typedef uint32_t W;
enum { EQ, NE, HS, LO, MI, PL, VS, VC, HI, LS, GE, LT, GT, LE };
constexpr int SP = 31, ZR = 31, FP = 29, LR = 30, STATE = 28, T0 = 16, T1 = 17;

struct Label { int at = -1; std::vector<int> from; };
struct Code {
    std::vector<W> w; int here() { return (int)w.size(); } void put(W x) { w.push_back(x); }
    void reach(int at, int to) { W &x = w[at]; int d = to - at; if ((x & 0x7C000000) == 0x14000000) x |= d & 0x3FFFFFF; else { if (d < -262144 || d > 262143) throw No{"too far"}; x |= (W)(d & 0x7FFFF) << 5; } }
    void jump(W x, Label &l) { put(x); if (l.at >= 0) reach(here() - 1, l.at); else l.from.push_back(here() - 1); }
    void set(Label &l) { l.at = here(); for (int f : l.from) reach(f, l.at); l.from.clear(); }
    void num(int r, uint64_t v, bool x) {
        if (!x) v &= 0xFFFFFFFF; W s = x ? 0x80000000 : 0; int n = x ? 4 : 2, zeros = 0, ones = 0;
        for (int i = 0; i < n; i++) { W h = v >> 16 * i & 0xFFFF; zeros += h == 0; ones += h == 0xFFFF; }
        bool inv = ones > zeros; bool first = true;
        for (int i = 0; i < n; i++) { W h = v >> 16 * i & 0xFFFF; if (h == (inv ? 0xFFFFu : 0u)) continue; if (first) { put((inv ? 0x12800000 : 0x52800000) | s | i << 21 | ((inv ? ~h : h) & 0xFFFF) << 5 | r); first = false; } else put(0x72800000 | s | i << 21 | h << 5 | r); }
        if (first) put((inv ? 0x12800000 : 0x52800000) | s | r);
    }
    void mov(int d, int n, bool x) { if (d != n) put((x ? 0xAA0003E0 : 0x2A0003E0) | n << 16 | d); }
    void fmov(int d, int n, bool dbl) { if (d != n) put((dbl ? 0x1E604000 : 0x1E204000) | n << 5 | d); }
    void r3(W op, int d, int n, int m, bool x) { put(op | (x ? 0x80000000 : 0) | m << 16 | n << 5 | d); }
    void addi(int d, int n, int64_t v) {   // on addresses; [d] may be the stack pointer
        if (v == 0) { if (d == SP || n == SP) put(0x91000000 | n << 5 | d); else mov(d, n, true); return; }
        if (v > 0 && v < 4096) put(0x91000000 | (W)v << 10 | n << 5 | d); else if (v < 0 && v > -4096) put(0xD1000000 | (W)-v << 10 | n << 5 | d);
        else { num(T1, v, true); put(0x8B206000 | T1 << 16 | n << 5 | d); }
    }
};
/// A mask as the instructions for and/or/xor can hold it: a run of ones, turned, repeated.
bool mask(uint64_t v, bool x, W &bits) {
    if (!x) { v &= 0xFFFFFFFF; v |= v << 32; }
    if (v == 0 || ~v == 0) return false;
    int size = 64; while (size > 2) { int h = size / 2; uint64_t m = (1ull << h) - 1; if ((v & m) != (v >> h & m)) break; size = h; }
    uint64_t m = size == 64 ? ~0ull : (1ull << size) - 1, e = v & m;
    for (int turn = 0; turn < size; turn++) {
        uint64_t back = turn ? ((e << turn | e >> (size - turn)) & m) : e; if (back & (back + 1)) continue;   // [back]: ones at the bottom only
        int ones = __builtin_popcountll(back); W imms = ((~(W)(size - 1) << 1) & 0x3F) | (W)(ones - 1), n = size == 64; if (size == 64) imms = ones - 1;
        bits = n << 22 | (W)turn << 16 | imms << 10; return true;
    }
    return false;
}

struct Value { int k; enum { NUM, REG, LOCAL, SLOT, BOX } in; int r = 0; int64_t n = 0; int small = 0; };   // SLOT, BOX: n is the place in the frame; BOX: a struct, r is its size
bool isFloat(int k) { return k == R4 || k == R8; }
int stackKind(int k) { switch (k & 255) { case I1: case U1: case I2: case U2: case I4: case U4: return I4; case I8: case U8: return I8; case REF: return REF; case PTR: return PTR; default: return k & 255; } }
bool wide(int k) { return k == I8 || k == REF || k == PTR; }

struct Maker {
    Unit &u; Func &f; Code c; std::vector<Value> st;
    std::vector<int> home, homeKind; std::vector<int64_t> place;   // of each parameter and local: its register, or where it is in the frame
    std::vector<char> sure;                                       // known not to be null since the last jump
    std::vector<Label> at; std::vector<int> shape; std::vector<std::vector<int>> shapes;
    std::vector<char> target; Label out, faults[8]; int64_t frame = 0; uint32_t freeInt = 0, freeFloat = 0; std::vector<int> savedInt, savedFloat; bool calls = false; int frameFix = 0, pc = 0;
    std::vector<std::pair<int, int>> *links;   // calls into functions of the same batch: (instruction, function)

    Maker(Unit &u, Func &f, std::vector<std::pair<int, int>> *links) : u(u), f(f), links(links) {}
    int64_t token(int64_t t) { Token &x = u.tokens[f.tokens.at(t)]; if (!x.known) throw No{"unknown token"}; return x.value; }
    int size(int k) { switch (k & 255) { case I1: case U1: return 1; case I2: case U2: return 2; case I4: case U4: case R4: return 4; case STRUCT: return (int)token(k >> 8); default: return 8; } }
    int64_t slot(int64_t bytes = 8) { int64_t p = frame; frame += (bytes + 7) & ~7ll; if (frame > 3800) throw No{"large frame"}; return p; }
    int local(int64_t a, bool arg) { int i = (int)a + (arg ? 0 : f.args); if (i < 0 || i >= (int)f.types.size() - 1) throw No{"local"}; return i; }
    int type(int l) { return f.types[l + 1]; }

    // ---- registers for values in between ----
    int takeInt() {
        if (!freeInt) spillOne(false); if (!freeInt) throw No{"registers"};
        int r = __builtin_ctz(freeInt); freeInt &= ~(1u << r); return r;
    }
    int takeFloat() { if (!freeFloat) spillOne(true); if (!freeFloat) throw No{"registers"}; int r = __builtin_ctz(freeFloat); freeFloat &= ~(1u << r); return r; }
    int take(int k) { return isFloat(k) ? takeFloat() : takeInt(); }
    void give(int k, int r) { if (isFloat(k)) { if (tempFloat >> r & 1) freeFloat |= 1u << r; } else if (tempInt >> r & 1) freeInt |= 1u << r; }
    uint32_t tempInt = 0, tempFloat = 0;
    void drop(const Value &v) { if (v.in == Value::REG) give(v.k, v.r); }
    void spillOne(bool fl) { for (auto &v : st) if (v.in == Value::REG && isFloat(v.k) == fl) { spill(v); return; } }
    std::vector<int64_t> slots;   // free again
    void giveSlot(int64_t p) { for (int64_t j : joints) if (j == p) return; slots.push_back(p); }
    void spill(Value &v) { if (v.in != Value::REG) return; int64_t p; if (slots.empty()) p = slot(); else { p = slots.back(); slots.pop_back(); } store(v.k, v.r, SP, p); give(v.k, v.r); v.in = Value::SLOT; v.n = p; }

    // ---- memory ----
    void load(int k, int r, int b, int64_t off) {
        int s; W op; switch (k & 255) {
            case I1: s = 0; op = 0x39C00000; break; case U1: s = 0; op = 0x39400000; break; case I2: s = 1; op = 0x79C00000; break; case U2: s = 1; op = 0x79400000; break;
            case I4: case U4: s = 2; op = 0xB9400000; break; case R4: s = 2; op = 0xBD400000; break; case R8: s = 3; op = 0xFD400000; break; default: s = 3; op = 0xF9400000; }
        if (off < 0 || off & ((1 << s) - 1) || off >> s > 4095) { c.addi(T0, b, off); b = T0; off = 0; }
        c.put(op | (W)(off >> s) << 10 | b << 5 | r);
    }
    void store(int k, int r, int b, int64_t off) {
        int s; W op; switch (k & 255) {
            case I1: case U1: s = 0; op = 0x39000000; break; case I2: case U2: s = 1; op = 0x79000000; break; case I4: case U4: s = 2; op = 0xB9000000; break;
            case R4: s = 2; op = 0xBD000000; break; case R8: s = 3; op = 0xFD000000; break; default: s = 3; op = 0xF9000000; }
        if (off < 0 || off & ((1 << s) - 1) || off >> s > 4095) { c.addi(T0, b, off); b = T0; off = 0; }
        c.put(op | (W)(off >> s) << 10 | b << 5 | r);
    }
    void copy(int to, int64_t t, int from, int64_t a, int n) {   // T0 and T1 are free here only if neither is an address
        if (n > 256) throw No{"large struct"}; int i = 0; int x = takeInt();
        for (int s : {8, 4, 2, 1}) for (; n - i >= s; i += s) { int k = s == 8 ? I8 : s == 4 ? U4 : s == 2 ? U2 : U1; load(k, x, from, a + i); store(k, x, to, t + i); }
        freeInt |= 1u << x;
    }
    void clear(int b, int64_t off, int n) { int i = 0; for (int s : {8, 4, 2, 1}) for (; n - i >= s; i += s) store(s == 8 ? I8 : s == 4 ? U4 : s == 2 ? U2 : U1, ZR, b, off + i); }

    // ---- values ----
    void push(int k, int r, int small = 0) { st.push_back({k, Value::REG, r, 0, small}); }
    void pushNum(int k, int64_t n) { st.push_back({k, Value::NUM, 0, n}); }
    Value pop() { if (st.empty()) throw No{"stack"}; Value v = st.back(); st.pop_back(); return v; }
    /// The register a value is in, fetching it first if it is elsewhere. To be given back with [done].
    int get(Value &v) {
        if (v.in == Value::REG) return v.r; if (v.in == Value::LOCAL) return home[v.r]; if (v.in == Value::BOX) throw No{"struct"};
        int r = take(v.k);
        if (v.in == Value::SLOT) { load(v.k, r, SP, v.n); giveSlot(v.n); }
        else if (isFloat(v.k)) { bool d = v.k == R8; if (v.n == 0) c.put((d ? 0x9E670000 : 0x1E270000) | ZR << 5 | r); else { c.num(T0, v.n, d); c.put((d ? 0x9E670000 : 0x1E270000) | T0 << 5 | r); } }
        else if (v.n == 0) { c.mov(r, ZR, true); } else c.num(r, v.n, wide(v.k));
        v.in = Value::REG; v.r = r; return r;
    }
    int getOrZero(Value &v) { return v.in == Value::NUM && v.n == 0 && !isFloat(v.k) ? ZR : get(v); }
    /// As a whole 64-bit number (int + address).
    int getWide(Value &v) { if (wide(v.k)) return get(v); if (v.k != I4) throw No{"kinds"}; if (v.in == Value::NUM) { v.k = I8; v.n = (int32_t)v.n; return get(v); } int a = get(v); Value o = v; int r = takeInt(); c.put(0x93407C00 | a << 5 | r); drop(o); v = {I8, Value::REG, r}; return r; }
    /// As a fraction of kind [k].
    int getFloat(Value &v, int k) { if (v.k == k) return get(v); if (!isFloat(v.k)) throw No{"kinds"}; int a = get(v), r = takeFloat(); c.put((k == R8 ? 0x1E22C000 : 0x1E624000) | a << 5 | r); drop(v); v = {k, Value::REG, r}; return r; }
    /// Where a result goes: straight into the local it is stored in next, or into a free register.
    bool direct = false;
    int into(int k) {
        direct = false; int n = pc + 1;
        if (n < (int)f.code.size() && !target[n] && (f.code[n].op == 0xFE0E || f.code[n].op == 0xFE0B)) {
            int l = local(f.code[n].a, f.code[n].op == 0xFE0B), t = type(l) & 255;
            if (home[l] >= 0 && stackKind(t) == k && t != I1 && t != U1 && t != I2 && t != U2) { bool used = false; for (auto &v : st) used |= v.in == Value::LOCAL && v.r == l; if (!used) { direct = true; sure[l] = 0; return home[l]; } }
        }
        return take(k);
    }
    void result(int k, int r, int small = 0) { if (direct) { pc++; direct = false; return; } push(k, r, small); }
    void detach(int l) { for (auto &v : st) if (v.in == Value::LOCAL && v.r == l) { int k = v.k, r = take(k); isFloat(k) ? c.fmov(r, home[l], k == R8) : c.mov(r, home[l], wide(k)); v.in = Value::REG; v.r = r; } }
    void narrow(int t, int d, int r) {
        W op = t == I1 ? 0x13001C00 : t == U1 ? 0x53001C00 : t == I2 ? 0x13003C00 : 0x53003C00; c.put(op | r << 5 | d);
    }
    static bool fits(const Value &v, int t) {   // a small number that is in range already
        if (v.in == Value::NUM) { int32_t n = (int32_t)v.n; return t == U1 ? n >= 0 && n < 256 : t == I1 ? n >= -128 && n < 128 : t == I2 ? n >= -32768 && n < 32768 : n >= 0 && n < 65536; }
        return v.small == t || (v.small == U1 && (t == U2 || t == I2)) || (v.small == I1 && t == I2);
    }

    void fault(Fault k, W branch) { c.jump(branch, faults[k]); }
    void notNull(Value &v, int r) { if (v.in == Value::LOCAL) { if (sure[v.r]) return; sure[v.r] = 1; } fault(NOTHING_THERE, 0xB4000000 | r); }

    // ---- setting up ----
    void assign() {
        int n = (int)f.types.size() - 1, m = (int)f.code.size(); std::vector<double> use(n); std::vector<char> open(n); std::vector<int> deep(m + 1);
        target.assign(m + 1, 0);
        auto to = [&](int from, int64_t t) { if (t < 0 || t >= m) throw No{"jump"}; target[t] = 1; if (t <= from) for (int i = (int)t; i <= from; i++) deep[i]++; };
        for (int i = 0; i < m; i++) { auto &x = f.code[i]; if (x.op >= 0x38 && x.op <= 0x44) to(i, x.a); else if (x.op == 0x45) for (int k = 0; k < f.more.at(x.a); k++) to(i, f.more.at(x.a + 1 + k)); }
        for (int i = 0; i < m; i++) {
            auto &x = f.code[i]; double w = 1; for (int d = 0; d < deep[i] && d < 5; d++) w *= 8;
            if (x.op >= 0xFE09 && x.op <= 0xFE0E) { int l = local(x.a, x.op <= 0xFE0B); use[l] += w; if (x.op == 0xFE0A || x.op == 0xFE0D) open[l] = 1; }
            if (x.op == 0x7A) for (int k = 0; k < f.more.at((uint32_t)x.a); k++) f.more.at((uint32_t)x.a + 1 + k);
            if ((x.op == 0x28 && !(x.a < 0 && x.a >= -9)) || x.op == 0x73 || x.op == 0x8D) calls = true;
            if ((x.op == 0x7D || x.op == 0x80) && (x.a & 255) == REF) calls = true;
            if (x.op == 0x5D) calls = true;   // the rest of a division of fractions is a function
        }
        home.assign(n, -1); place.assign(n, -1); sure.assign(n, 0); homeKind.resize(n);
        std::vector<int> ints, floats; if (!calls) { for (int r = 9; r <= 15; r++) ints.push_back(r); for (int r = 16; r <= 31; r++) floats.push_back(r); }
        for (int r = 19; r <= 27; r++) ints.push_back(r); for (int r = 8; r <= 15; r++) floats.push_back(r);
        tempInt = calls ? 0xFFFF : 0x1FF; tempFloat = calls ? 0xFFFF00FF : 0xFF; size_t i = 0, d = 0;
        for (;;) {
            int best = -1; for (int l = 0; l < n; l++) if (home[l] < 0 && place[l] < 0 && !open[l] && (type(l) & 255) != STRUCT && use[l] > 0 && (best < 0 || use[l] > use[best])) best = l;
            if (best < 0) break; bool fl = isFloat(type(best) & 255);
            if (fl ? d < floats.size() : i < ints.size()) { int r = home[best] = fl ? floats[d++] : ints[i++]; if (fl ? r >= 8 && r <= 15 : r >= 19) (fl ? savedFloat : savedInt).push_back(r); }
            else place[best] = slot();
        }
        for (int l = 0; l < n; l++) if (home[l] < 0 && place[l] < 0) place[l] = slot((type(l) & 255) == STRUCT ? size(type(l)) : 8);
        freeInt = tempInt; freeFloat = tempFloat;
    }
    int savedSize() { return 16 + (((int)savedInt.size() + 1) / 2 + ((int)savedFloat.size() + 1) / 2) * 16; }
    void saved(bool back) {
        int off = 16; for (size_t i = 0; i < savedInt.size(); i += 2, off += 16) c.put((back ? 0xA9400000 : 0xA9000000) | (W)(off / 8) << 15 | (i + 1 < savedInt.size() ? savedInt[i + 1] : ZR) << 10 | FP << 5 | savedInt[i]);
        for (size_t i = 0; i < savedFloat.size(); i += 2, off += 16) { if (i + 1 < savedFloat.size()) c.put((back ? 0x6D400000 : 0x6D000000) | (W)(off / 8) << 15 | savedFloat[i + 1] << 10 | FP << 5 | savedFloat[i]); else c.put((back ? 0xFD400000 : 0xFD000000) | (W)(off / 8) << 10 | FP << 5 | savedFloat[i]); }
    }
    void prologue() {
        int s = savedSize(); c.put(0xA9800000 | (W)(-(s / 8) & 0x7F) << 15 | LR << 10 | SP << 5 | FP); c.put(0x910003FD); saved(false); frameFix = c.here(); c.put(0);
        int x = 0, d = 0; std::vector<std::pair<int, int>> late;
        for (int l = 0; l < f.args; l++) {
            int k = type(l), b = k & 255;
            if (b == STRUCT) { int r = x++; if (r > 7) throw No{"many parameters"}; copyParam(l, r, size(k)); }
            else if (isFloat(b)) { int r = d++; if (home[l] >= 0) c.fmov(home[l], r, b == R8); else store(b, r, SP, place[l]); }
            else { int r = x++; if (home[l] >= 0) c.mov(home[l], r, true); else store(I8, r, SP, place[l]); }
        }
        for (int l = f.args; l < (int)f.types.size() - 1; l++) {
            int b = type(l) & 255; if (b == STRUCT) clear(SP, place[l], size(type(l))); else if (home[l] < 0) store(I8, ZR, SP, place[l]);
            else if (isFloat(b)) c.put(0x9E670000 | ZR << 5 | home[l]); else c.mov(home[l], ZR, true);
        }
    }
    void copyParam(int l, int r, int n) { int i = 0; for (int s : {8, 4, 2, 1}) for (; n - i >= s; i += s) { int k = s == 8 ? I8 : s == 4 ? U4 : s == 2 ? U2 : U1; load(k, T1, r, i); store(k, T1, SP, place[l] + i); } }
    void epilogue() { c.set(out); c.put(0x910003BF); saved(true); c.put(0xA8C00000 | (W)(savedSize() / 8 & 0x7F) << 15 | LR << 10 | SP << 5 | FP); c.put(0xD65F03C0); }

    // ---- jumps ----
    /// Values that are still waiting when the code jumps or is jumped to have one place each, so that every way there finds them.
    void settle() { for (size_t i = 0; i < st.size(); i++) { Value &v = st[i]; int64_t p = joint(i); if (v.in == Value::BOX) throw No{"struct at a jump"}; if (v.in == Value::SLOT && v.n == p) continue; Value w = v; int r = get(w); store(w.k, r, SP, p); drop(w); v = {v.k, Value::SLOT, 0, p}; } }
    std::vector<int64_t> joints; int64_t joint(size_t i) { while (joints.size() <= i) joints.push_back(slot()); return joints[i]; }
    void arrive(int t) {
        std::vector<int> k; for (auto &v : st) k.push_back(v.k);
        if (shape[t] < 0) { if (t <= pc && !st.empty()) throw No{"values over a jump back"}; shape[t] = (int)shapes.size(); shapes.push_back(k); }
        else if (shapes[shape[t]].size() != k.size()) throw No{"stack differs"};
        else for (size_t i = 0; i < k.size(); i++) if (stackKind(shapes[shape[t]][i]) != stackKind(k[i]) && !(wide(k[i]) && wide(shapes[shape[t]][i]))) throw No{"stack differs"};
    }
    void branch(W op, int t) { arrive(t); c.jump(op, at[t]); }

    /// Compares two values; what to test for then. [un]: without signs, or true if one isn't a number.
    int compare(Value &a, Value &b, int cond, bool un) {
        static const int plain[] = {EQ, NE, GE, GT, LE, LT}, unsig[] = {EQ, NE, HS, HI, LS, LO}, fl[] = {EQ, NE, GE, GT, LS, MI}, flun[] = {EQ, NE, HS, HI, LE, LT};
        if (isFloat(a.k) || isFloat(b.k)) { int k = a.k == R4 && b.k == R4 ? R4 : R8; int x = getFloat(a, k), y = getFloat(b, k); c.put((k == R8 ? 0x1E602000 : 0x1E202000) | y << 16 | x << 5); return un ? flun[cond] : fl[cond]; }
        bool x = wide(a.k) || wide(b.k); int l = x ? getWide(a) : get(a);
        if (b.in == Value::NUM) { int64_t n = x ? (b.k == I4 ? (int32_t)b.n : b.n) : (int32_t)b.n; if (n >= 0 && n < 4096) { c.put((x ? 0xF100001F : 0x7100001F) | (W)n << 10 | l << 5); return (un ? unsig : plain)[cond]; } if (n < 0 && n > -4096) { c.put((x ? 0xB100001F : 0x3100001F) | (W)-n << 10 | l << 5); return (un ? unsig : plain)[cond]; } }
        int r = x ? getWide(b) : get(b); c.put((x ? 0xEB00001F : 0x6B00001F) | r << 16 | l << 5); return (un ? unsig : plain)[cond];
    }
    void test(int cond, bool un) {
        Value b = pop(), a = pop(); int n = pc + 1;
        if (n < (int)f.code.size() && !target[n] && (f.code[n].op == 0x39 || f.code[n].op == 0x3A)) { settleLater(a, b); int q = compare(a, b, cond, un); drop(a); drop(b); pc++; if (f.code[n].op == 0x39) q ^= 1; branch(0x54000000 | q, (int)f.code[n].a); return; }
        int q = compare(a, b, cond, un); drop(a); drop(b); int r = into(I4); c.put(0x1A9F07E0 | (q ^ 1) << 12 | r); result(I4, r, U1);
    }
    void settleLater(Value &a, Value &b) { if (st.empty()) return; hold(a); hold(b); settle(); }
    void hold(Value &v) { (void)v; }

    // ---- arithmetic ----
    void math(int op) {
        Value b = pop(), a = pop();
        if (isFloat(a.k) || isFloat(b.k)) {
            int k = a.k == R4 && b.k == R4 ? R4 : R8; int x = getFloat(a, k), y = getFloat(b, k); if (op == 0x5D) { st.push_back(a); st.push_back(b); helper(k == R8 ? (void *)(double (*)(double, double))fmod : (void *)(float (*)(float, float))fmodf, 2, k); return; }
            W o; switch (op) { case 0x58: o = 0x1E202800; break; case 0x59: o = 0x1E203800; break; case 0x5A: o = 0x1E200800; break; case 0x5B: o = 0x1E201800; break; default: throw No{"arithmetic"}; }
            drop(a); drop(b); int r = into(k); c.put(o | (k == R8 ? 0x400000 : 0) | y << 16 | x << 5 | r); result(k, r); return;
        }
        bool shift = op >= 0x62 && op <= 0x64, x = shift ? wide(a.k) : wide(a.k) || wide(b.k); int k = !x ? I4 : a.k == PTR || b.k == PTR || a.k == REF ? (op == 0x59 && b.k == PTR ? I8 : PTR) : I8; if (x) { if (a.k == I8 && b.k == I8) k = I8; }
        if (a.in == Value::NUM && b.in != Value::NUM && (op == 0x58 || op == 0x5A || op == 0x5F || op == 0x60 || op == 0x61)) std::swap(a, b);
        int n = x ? getWide(a) : get(a); W s = x ? 0x80000000 : 0;
        if (b.in == Value::NUM) {
            int64_t v = x && b.k != I4 ? b.n : (int32_t)b.n; int bits = x ? 64 : 32; W m = 0; bool did = true; W o = 0;
            switch (op) {
                case 0x58: case 0x59: { int64_t w = op == 0x59 ? -v : v; if (w >= 0 && w < 4096) o = 0x11000000 | (W)w << 10; else if (w < 0 && w > -4096) o = 0x51000000 | (W)-w << 10; else did = false; break; }
                case 0x5F: if (mask(v, x, m)) o = 0x12000000 | m; else did = false; break;
                case 0x60: if (mask(v, x, m)) o = 0x32000000 | m; else did = false; break;
                case 0x61: if (mask(v, x, m)) o = 0x52000000 | m; else did = false; break;
                case 0x5A: if (v > 0 && !(v & (v - 1))) { int sh = __builtin_ctzll(v); o = (x ? 0x53400000 : 0x53000000) | (W)((bits - sh) & (bits - 1)) << 16 | (W)(bits - 1 - sh) << 10; } else did = false; break;
                case 0x62: { int sh = v & (bits - 1); o = (x ? 0x53400000 : 0x53000000) | (W)((bits - sh) & (bits - 1)) << 16 | (W)(bits - 1 - sh) << 10; break; }
                case 0x63: o = (x ? 0x13400000 : 0x13000000) | (W)(v & (bits - 1)) << 16 | (W)(bits - 1) << 10; break;
                case 0x64: o = (x ? 0x53400000 : 0x53000000) | (W)(v & (bits - 1)) << 16 | (W)(bits - 1) << 10; break;
                case 0x5C: case 0x5E: { uint64_t w = x ? v : (uint32_t)v; if (w && !(w & (w - 1)) && w > 1) { if (op == 0x5C) o = (x ? 0x53400000 : 0x53000000) | (W)__builtin_ctzll(w) << 16 | (W)(bits - 1) << 10; else if (mask(w - 1, x, m)) o = 0x12000000 | m; else did = false; } else did = false; break; }
                default: did = false;
            }
            if (did) { drop(a); int sm = op == 0x5F && v >= 0 && v < 256 ? U1 : op == 0x5F && v >= 0 && v < 65536 ? U2 : 0; int r = into(k); c.put(o | s | n << 5 | r); result(k, r, sm); return; }
        }
        bool constant = b.in == Value::NUM; int64_t v = b.n; int m = x && !shift ? getWide(b) : get(b); W o = 0;
        switch (op) {
            case 0x58: o = 0x0B000000; break; case 0x59: o = 0x4B000000; break; case 0x5A: o = 0x1B007C00; break; case 0x5F: o = 0x0A000000; break; case 0x60: o = 0x2A000000; break; case 0x61: o = 0x4A000000; break;
            case 0x62: o = 0x1AC02000; break; case 0x63: o = 0x1AC02800; break; case 0x64: o = 0x1AC02400; break;
            case 0x5B: case 0x5C: case 0x5D: case 0x5E: {
                bool un = op == 0x5C || op == 0x5E; if (!constant || v == 0) fault(BY_ZERO, 0x34000000 | s | m);
                if (!un && (!constant || (int32_t)v == -1)) { Label on; c.put((x ? 0xB100041F : 0x3100041F) | m << 5); c.jump(0x54000000 | NE, on); c.num(T0, x ? 0x8000000000000000ull : 0x80000000ull, x); c.put((x ? 0xEB00001F : 0x6B00001F) | T0 << 16 | n << 5); fault(TOO_LARGE, 0x54000000 | EQ); c.set(on); }   // the smallest number by -1
                if (op == 0x5B || op == 0x5C) { drop(a); drop(b); int r = into(k); c.r3(un ? 0x1AC00800 : 0x1AC00C00, r, n, m, x); result(k, r); return; }
                c.r3(un ? 0x1AC00800 : 0x1AC00C00, T0, n, m, x); drop(a); drop(b); int r = into(k); c.put(0x1B008000 | s | m << 16 | n << 10 | T0 << 5 | r); result(k, r); return;
            }
            default: throw No{"arithmetic"};
        }
        drop(a); drop(b); int r = into(k); c.r3(o, r, n, m, x); result(k, r);
    }
    void convert(int to, bool un = false) {   // to a kind; PTR: as wide as an address; [un]: from a number without a sign to a fraction
        Value v = pop(); int b = to & 255;
        if (v.in == Value::NUM && !isFloat(v.k) && !isFloat(b)) { int64_t n = v.k == I4 ? (int32_t)v.n : v.n; switch (b) { case I1: n = (int8_t)n; break; case U1: n = (uint8_t)n; break; case I2: n = (int16_t)n; break; case U2: n = (uint16_t)n; break; case I4: case U4: n = (int32_t)n; break; case U8: if (v.k == I4) n = (uint32_t)n; break; case PTR: if (un && v.k == I4) n = (uint32_t)n; break; } pushNum(stackKind(b), n); return; }
        if (isFloat(b)) {
            if (isFloat(v.k)) { if (v.k == b) { st.push_back(v); return; } int a = get(v); drop(v); int r = into(b); c.put((b == R8 ? 0x1E22C000 : 0x1E624000) | a << 5 | r); result(b, r); return; }
            int a = get(v); drop(v); int r = into(b); c.put(0x1E220000 | (wide(v.k) ? 0x80000000 : 0) | (b == R8 ? 0x400000 : 0) | (un ? 0x10000 : 0) | a << 5 | r); result(b, r); return;
        }
        int k = stackKind(b); if (k == PTR) k = PTR;
        if (isFloat(v.k)) {
            int a = get(v); bool d = v.k == R8; W base = 0x1E380000 | (d ? 0x400000 : 0);
            if (b == U8) { int r = takeInt(); c.put(base | 0x80000000 | a << 5 | r); c.put(base | 0x80010000 | a << 5 | T0); c.put((d ? 0x1E602008 : 0x1E202008) | a << 5); c.put(0x9A800000 | T0 << 16 | LS << 12 | r << 5 | r); drop(v); push(k, r); return; }
            if (b == I4) { drop(v); int r = into(k); c.put(base | a << 5 | r); result(k, r); return; }
            drop(v); int r = takeInt(); c.put(base | 0x80000000 | a << 5 | r); if (b == I1 || b == U1 || b == I2 || b == U2) { narrow(b, r, r); push(k, r, b); } else push(k, r); return;
        }
        switch (b) {
            case I1: case U1: case I2: case U2: { if (!wide(v.k) && fits(v, b)) { st.push_back(v); return; } int a = get(v); drop(v); int r = into(I4); narrow(b, r, a); result(I4, r, b); return; }
            case I4: case U4: if (!wide(v.k)) { st.push_back(v); return; } if (v.in == Value::REG) { v.k = I4; v.small = 0; st.push_back(v); return; } { int a = get(v); drop(v); int r = into(I4); c.put(0x2A0003E0 | a << 16 | r); result(I4, r); return; }
            default: if (wide(v.k)) { if (v.k != REF || k != I8) v.k = v.k == REF ? PTR : k == PTR ? v.k : k; st.push_back(v); return; } { bool sign = b == I8 || (b == PTR && !un); int a = get(v); drop(v); int r = into(k); c.put(sign ? 0x93407C00 | a << 5 | r : 0x2A0003E0 | a << 16 | r); result(k, r); return; }
        }
    }

    // ---- lists ----
    /// Checks the index and leaves the address of the first element in T0.
    int element(Value &a, Value &i, bool &x) {
        int r = get(a); x = wide(i.k); int n = get(i); notNull(a, r); c.put(0xB9400000 | (W)(engine.length / 4) << 10 | r << 5 | T0);
        c.put((x ? 0xEB00001F : 0x6B00001F) | T0 << 16 | n << 5); fault(OUT_OF_RANGE, 0x54000000 | HS); return n;
    }
    void ldelem(int k) {
        Value i = pop(), a = pop(); int b = k & 255; bool x; int n = element(a, i, x), r = get(a);
        if (b == STRUCT) { int s = size(k); int64_t p = slot(s); c.num(T1, s, false); address(T0, r, n, x); int t = takeInt(); c.mov(t, T0, true); copy(SP, p, t, engine.data, s); freeInt |= 1u << t; drop(a); drop(i); st.push_back({STRUCT, Value::BOX, s, p}); return; }
        c.put(0x91000000 | (W)engine.data << 10 | r << 5 | T0); drop(a); drop(i); int d = into(stackKind(b)); indexed(b, d, n, x, false); result(stackKind(b), d, b <= U2 ? b : 0);
    }
    void address(int d, int r, int n, bool x) { if (x) c.put(0x9B000000 | T1 << 16 | r << 10 | n << 5 | d); else c.put(0x9BA00000 | T1 << 16 | r << 10 | n << 5 | d); }   // r + n * T1
    void indexed(int b, int d, int n, bool x, bool put) {
        W op; int s = 1; switch (b) { case I1: op = 0x38E00800; s = 0; break; case U1: op = 0x38600800; s = 0; break; case I2: op = 0x78E00800; break; case U2: op = 0x78600800; break; case I4: case U4: op = 0xB8600800; break; case R4: op = 0xBC600800; break; case R8: op = 0xFC600800; break; default: op = 0xF8600800; }
        if (put) op = (op & ~0x00C00000u) | 0; c.put(op | (put ? 0 : 0) | n << 16 | (x ? 3 : 2) << 13 | (W)s << 12 | T0 << 5 | d);
    }
    void stelem(int k) {
        Value v = pop(), i = pop(), a = pop(); int b = k & 255; bool x; if (b == REF) throw No{"objects in a list"};
        if (b == STRUCT) { int s = size(k); if (v.in != Value::BOX) throw No{"struct"}; int n = element(a, i, x), r = get(a); c.num(T1, s, false); address(T0, r, n, x); int t = takeInt(); c.mov(t, T0, true); copy(t, engine.data, SP, v.n, s); freeInt |= 1u << t; drop(a); drop(i); return; }
        int w = isFloat(b) ? getFloat(v, b) : getOrZero(v); int n = element(a, i, x), r = get(a); c.put(0x91000000 | (W)engine.data << 10 | r << 5 | T0); indexed(b, w, n, x, true); drop(a); drop(i); drop(v);
    }
    void ldelema(int k) { Value i = pop(), a = pop(); bool x; int n = element(a, i, x), r = get(a); c.num(T1, size(k), false); int d = takeInt(); address(d, r, n, x); c.addi(d, d, engine.data); drop(a); drop(i); push(PTR, d); }

    // ---- fields and addresses ----
    void ldfld(int64_t a, bool addr) {
        Value o = pop(); int k = (int)(a & 0xFFFFFFFF), b = k & 255; int64_t off = token(a >> 32);
        if (o.in == Value::BOX) { if (addr) throw No{"address of a value"}; if (b == STRUCT) { st.push_back({STRUCT, Value::BOX, size(k), o.n + off}); return; } int d = into(stackKind(b)); load(b, d, SP, o.n + off); result(stackKind(b), d, b <= U2 ? b : 0); return; }
        int r = get(o); notNull(o, r);
        if (addr) { drop(o); int d = takeInt(); c.addi(d, r, off); push(PTR, d); return; }
        fetch(k, o, r, off);
    }
    void fetch(int k, Value &o, int r, int64_t off) {
        int b = k & 255; if (b == STRUCT) { int s = size(k); int64_t p = slot(s); copy(SP, p, r, off, s); drop(o); st.push_back({STRUCT, Value::BOX, s, p}); return; }
        drop(o); int d = into(stackKind(b)); load(b, d, r, off); result(stackKind(b), d, b <= U2 ? b : 0);
    }
    void put(int k, Value &v, int r, int64_t off) {
        int b = k & 255; if (b == STRUCT) { if (v.in != Value::BOX) throw No{"struct"}; copy(r, off, SP, v.n, size(k)); return; }
        int w = isFloat(b) ? getFloat(v, b) : getOrZero(v); store(b, w, r, off);
    }
    void stfld(int64_t a) {
        Value v = pop(), o = pop(); int k = (int)(a & 0xFFFFFFFF); int64_t off = token(a >> 32); if (o.in == Value::BOX) throw No{"field of a value"};
        if ((k & 255) == REF) { int r = get(o); notNull(o, r); int t = takeInt(); c.addi(t, r, off); st.push_back(o); push(PTR, t); st.push_back(v); helper((void *)loop_keep, 3, VOID); return; }
        if (v.in != Value::BOX && v.in != Value::NUM) get(v); int r = get(o); notNull(o, r); put(k, v, r, off); drop(o); drop(v);
    }
    void statics(int op, int64_t a) {
        int k = (int)(a & 0xFFFFFFFF); int64_t at = token(a >> 32);
        if (op == 0x7F) { int r = takeInt(); c.num(r, at, true); push(PTR, r); return; }
        if (op == 0x80) { Value v = pop(); if ((k & 255) == REF) { pushNum(PTR, 0); pushNum(PTR, at); st.push_back(v); helper((void *)loop_keep, 3, VOID); return; } if (v.in != Value::BOX) isFloat(k & 255) ? getFloat(v, k & 255) : getOrZero(v); int r = takeInt(); c.num(r, at, true); put(k, v, r, 0); freeInt |= 1u << r; drop(v); return; }
        int r = takeInt(); c.num(r, at, true); Value o{PTR, Value::REG, r}; fetch(k, o, r, 0);
    }

    // ---- calls ----
    struct Move { bool fl; int to; Value v; };
    /// Puts the top [n] values where a function expects them (whole numbers x0.., fractions d0..); everything else goes out of the way.
    void arguments(int n, const std::vector<int> *kinds) {
        int base = (int)st.size() - n; if (base < 0) throw No{"stack"}; for (int i = 0; i < base; i++) spill(st[i]);
        std::vector<Move> moves; int x = 0, d = 0;
        for (int i = 0; i < n; i++) { Value &v = st[base + i]; int want = kinds ? (*kinds)[i] & 255 : v.k; if (isFloat(want)) { getFloat(v, want); moves.push_back({true, d++, v}); } else { if (v.in != Value::BOX && wide(stackKind(want)) && !wide(v.k)) getWide(v); moves.push_back({false, x++, v}); } }
        if (x > 8 || d > 8) throw No{"many parameters"};
        // registers first: one whose goal nobody still needs; a ring is broken over a spare register
        auto busy = [&](bool fl, int r, size_t but) { for (size_t j = 0; j < moves.size(); j++) if (j != but && moves[j].fl == fl && ((moves[j].v.in == Value::REG && moves[j].v.r == r))) return true; return false; };
        std::vector<Move> after; for (size_t i = 0; i < moves.size();) { if (moves[i].v.in != Value::REG) { after.push_back(moves[i]); moves.erase(moves.begin() + i); } else i++; }
        while (!moves.empty()) {
            bool any = false;
            for (size_t i = 0; i < moves.size(); i++) { Move &m = moves[i]; if (m.v.r != m.to && busy(m.fl, m.to, i)) continue; m.fl ? c.fmov(m.to, m.v.r, true) : c.mov(m.to, m.v.r, true); moves.erase(moves.begin() + i); any = true; break; }
            if (!any) { Move &m = moves[0]; if (m.fl) { int s = 31; while (busy(true, s, 99)) s--; c.fmov(s, m.v.r, true); m.v.r = s; } else { int s = busy(false, T0, 99) ? T1 : T0; c.mov(s, m.v.r, true); m.v.r = s; } }
        }
        for (auto &m : after) {
            if (m.v.in == Value::LOCAL) m.fl ? c.fmov(m.to, home[m.v.r], true) : c.mov(m.to, home[m.v.r], true); else if (m.v.in == Value::BOX) c.addi(m.to, SP, m.v.n); else if (m.v.in == Value::SLOT) { load(m.v.k, m.to, SP, m.v.n); giveSlot(m.v.n); }
            else if (m.fl) { c.num(T0, m.v.n, true); c.put(0x9E670000 | T0 << 5 | m.to); } else if (m.v.n == 0) c.mov(m.to, ZR, true); else c.num(m.to, m.v.n, wide(m.v.k));
        }
        st.resize(base); freeInt = tempInt; freeFloat = tempFloat;
    }
    void answer(int k, bool may) {
        if (may) { c.put(0xF9400000 | STATE << 5 | T0); c.jump(0xB5000000 | T0, out); }
        int b = k & 255; if (b == VOID) return; int s = stackKind(b); if (isFloat(b)) { int r = into(b); c.fmov(r, 0, b == R8); result(b, r); } else { int r = into(s); c.mov(r, 0, wide(s)); result(s, r, b <= U2 ? b : 0); }
    }
    void helper(void *fn, int n, int gives, bool may = false) {
        if (!calls) throw No{"unexpected call"}; arguments(n, nullptr);
        if (may) { int x = n; c.mov(x, STATE, true); }
        c.num(T0, (uint64_t)fn, true); c.put(0xD63F0000 | T0 << 5); answer(gives, may);
    }
    void call(int64_t a, bool make, int64_t what) {
        if (a < 0) { known((int)-a); return; }
        int g = f.calls.at(a & 0x3FFFFFFF); Func &to = u.funcs[g]; std::vector<int> kinds(to.types.begin() + 1, to.types.begin() + 1 + to.args); int n = to.args;
        if (make) { int s = size((int)what); int64_t p = slot(s); clear(SP, p, s); int r = takeInt(); c.addi(r, SP, p); st.insert(st.end() - (n - 1), Value{PTR, Value::REG, r}); arguments(n, &kinds); jumpTo(g); answer(VOID, true); st.push_back({STRUCT, Value::BOX, s, p}); return; }
        if (a >> 30 & 1) { if ((int)st.size() < n) throw No{"stack"}; Value &o = st[st.size() - n]; int r = get(o); notNull(o, r); }
        arguments(n, &kinds); jumpTo(g); answer(to.types[0], true);
    }
    void jumpTo(int g) { Func &to = u.funcs[g]; if (to.state == 1) { c.num(T0, (uint64_t)to.at, true); c.put(0xD63F0000 | T0 << 5); } else { links->push_back({c.here(), g}); c.put(0x94000000); } }
    void known(int n) {
        switch (n) {
            case 1: case 3: { Value v = pop(); int r = get(v); notNull(v, r); drop(v); int d = into(I4); load(I4, d, r, n == 1 ? engine.text : engine.length); result(I4, d); return; }
            case 2: { Value i = pop(), s = pop(); int r = get(s), x = get(i); notNull(s, r); load(I4, T0, r, engine.text); c.put(0x6B00001F | T0 << 16 | x << 5); fault(OUT_OF_RANGE, 0x54000000 | HS); c.put(0x91000000 | (W)engine.letters << 10 | r << 5 | T0); drop(s); drop(i); int d = into(I4); indexed(U2, d, x, false, false); result(I4, d, U2); return; }
            case 4: case 5: case 6: case 8: case 9: { int k = n == 6 ? R4 : R8; Value v = pop(); int r = getFloat(v, k); drop(v); int d = into(k); c.put((n == 4 ? 0x1E61C000 : n == 5 ? 0x1E60C000 : n == 6 ? 0x1E20C000 : n == 8 ? 0x1E654000 : 0x1E64C000) | r << 5 | d); result(k, d); return; }
#define FN1(f) (void *)(double (*)(double))f
            case 10: unary(FN1(sin)); return; case 11: unary(FN1(cos)); return; case 12: unary(FN1(tan)); return; case 13: unary(FN1(atan)); return; case 14: unary(FN1(exp)); return; case 15: unary(FN1(log)); return; case 18: unary(FN1(log10)); return; case 19: unary(FN1(asin)); return; case 20: unary(FN1(acos)); return;
            case 16: binary((void *)(double (*)(double, double))pow); return; case 17: binary((void *)(double (*)(double, double))atan2); return;
            case 30: helper((void *)loop_blocks, 5, VOID, true); return; case 31: helper((void *)loop_copy, 5, VOID, true); return;
            case 33: helper((void *)loop_clear, 3, VOID, true); return;
            case 32: { Value m = pop(), b = pop(), a = pop(); st.push_back(a); pushNum(I4, 0); st.push_back(b); pushNum(I4, 0); st.push_back(m); helper((void *)loop_copy, 5, VOID, true); return; }
        }
        throw No{"unknown function"};
    }
    void unary(void *fn) { getFloat(st.back(), R8); helper(fn, 1, R8); }
    void binary(void *fn) { if (st.size() < 2) throw No{"stack"}; getFloat(st[st.size() - 2], R8); getFloat(st.back(), R8); helper(fn, 2, R8); }

    // ---- one instruction ----
    void step(Ins &i) {
        int64_t a = i.a;
        switch (i.op) {
            case 0x00: return;
            case 0xFE09: case 0xFE0C: { int l = local(a, i.op == 0xFE09), k = type(l), b = k & 255; if (b == STRUCT) { int s = size(k); int64_t p = slot(s); copy(SP, p, SP, place[l], s); st.push_back({STRUCT, Value::BOX, s, p}); return; }
                if (home[l] >= 0) { st.push_back({stackKind(b), Value::LOCAL, l, 0, b <= U2 ? b : 0}); return; } int r = into(stackKind(b)); load(b, r, SP, place[l]); result(stackKind(b), r, b <= U2 ? b : 0); return; }
            case 0xFE0A: case 0xFE0D: { int r = takeInt(); c.addi(r, SP, place[local(a, i.op == 0xFE0A)]); push(PTR, r); return; }
            case 0xFE0B: case 0xFE0E: {
                int l = local(a, i.op == 0xFE0B), k = type(l), b = k & 255; Value v = pop(); sure[l] = 0;
                if (b == STRUCT) { if (v.in != Value::BOX) throw No{"struct"}; copy(SP, place[l], SP, v.n, size(k)); return; }
                if (home[l] < 0) { int r = isFloat(b) ? getFloat(v, b) : wide(b) || b == U8 || b == I8 ? (v.in == Value::NUM && v.n == 0 ? ZR : getWide(v)) : getOrZero(v); store(b, r, SP, place[l]); drop(v); return; }
                detach(l); int d = home[l];
                if (v.in == Value::LOCAL && v.r == l) return;
                if (isFloat(b)) { if (v.k == b) { if (v.in == Value::SLOT) { load(b, d, SP, v.n); giveSlot(v.n); } else { int r = get(v); c.fmov(d, r, b == R8); } } else { if (!isFloat(v.k)) throw No{"kinds"}; int r = get(v); c.put((b == R8 ? 0x1E22C000 : 0x1E624000) | r << 5 | d); } drop(v); return; }
                bool w = wide(stackKind(b)); if (v.in == Value::BOX || isFloat(v.k)) throw No{"kinds"};
                if (b <= U2 && !fits(v, b)) { int r = get(v); narrow(b, d, r); drop(v); return; }
                if (v.in == Value::NUM) { if (v.n == 0) c.mov(d, ZR, true); else c.num(d, v.k == I4 && w ? (int32_t)v.n : v.n, w); return; }
                if (v.in == Value::SLOT && wide(v.k) == w) { load(v.k, d, SP, v.n); giveSlot(v.n); return; }
                int r = get(v); if (w && !wide(v.k)) c.put(0x93407C00 | r << 5 | d); else c.mov(d, r, w); drop(v); return; }
            case 0x20: pushNum(I4, a); return; case 0x21: pushNum(I8, a); return; case 0x22: pushNum(R4, a & 0xFFFFFFFF); return; case 0x23: pushNum(R8, a); return; case 0x14: pushNum(REF, 0); return;
            case 0x25: { Value v = st.empty() ? throw No{"stack"} : st.back(); if (v.in == Value::SLOT) { get(st.back()); v = st.back(); } if (v.in == Value::REG) { int r = take(v.k); isFloat(v.k) ? c.fmov(r, st.back().r, v.k == R8) : c.mov(r, st.back().r, wide(v.k)); push(v.k, r, v.small); } else st.push_back(v); return; }
            case 0x26: { Value v = pop(); if (v.in == Value::SLOT) giveSlot(v.n); drop(v); return; }
            case 0x58: case 0x59: case 0x5A: case 0x5B: case 0x5C: case 0x5D: case 0x5E: case 0x5F: case 0x60: case 0x61: case 0x62: case 0x63: case 0x64: math(i.op); return;
            case 0x65: { Value v = pop(); int r = get(v); drop(v); if (isFloat(v.k)) { int d = into(v.k); c.put((v.k == R8 ? 0x1E614000 : 0x1E214000) | r << 5 | d); result(v.k, d); } else { bool x = wide(v.k); int d = into(v.k); c.r3(0x4B000000, d, ZR, r, x); result(v.k, d); } return; }
            case 0x66: { Value v = pop(); int r = get(v); drop(v); bool x = wide(v.k); int d = into(v.k); c.put((x ? 0xAA2003E0 : 0x2A2003E0) | r << 16 | d); result(v.k, d); return; }
            case 0x67: convert(I1); return; case 0x68: convert(I2); return; case 0x69: convert(I4); return; case 0x6A: convert(I8); return; case 0x6B: convert(R4); return; case 0x6C: convert(R8); return; case 0x6D: convert(U4); return; case 0x6E: convert(U8); return;
            case 0xD1: convert(U2); return; case 0xD2: convert(U1); return; case 0xD3: convert(PTR); return; case 0xE0: convert(PTR, true); return; case 0x76: convert(R8, true); return;
            case 0xFE01: test(0, false); return; case 0xFE02: test(3, false); return; case 0xFE03: test(3, true); return; case 0xFE04: test(5, false); return; case 0xFE05: test(5, true); return;
            case 0x38: settle(); branch(0x14000000, (int)a); dead = true; return;
            case 0x39: case 0x3A: { Value v = pop(); if (isFloat(v.k)) throw No{"kinds"}; int r = get(v); keepOver(v); W op = (i.op == 0x39 ? 0x34000000 : 0x35000000) | (wide(v.k) ? 0x80000000 : 0) | r; drop(v); branch(op, (int)a); return; }
            case 0x3B: way(0, false, a); return; case 0x3C: way(2, false, a); return; case 0x3D: way(3, false, a); return; case 0x3E: way(4, false, a); return; case 0x3F: way(5, false, a); return;
            case 0x40: way(1, true, a); return; case 0x41: way(2, true, a); return; case 0x42: way(3, true, a); return; case 0x43: way(4, true, a); return; case 0x44: way(5, true, a); return;
            case 0x45: { Value v = pop(); int n = f.more.at(a), r = get(v); keepOver(v); if (n > 512) throw No{"large switch"}; for (int k = 0; k < n; k++) { if (k < 4096) c.put(0x7100001F | (W)k << 10 | r << 5); branch(0x54000000 | EQ, f.more.at(a + 1 + k)); } drop(v); return; }
            case 0x2A: { int k = f.types[0], b = k & 255; if (b != VOID) { Value v = pop(); if (isFloat(b)) { int r = getFloat(v, b); c.fmov(0, r, b == R8); } else { if (v.in == Value::NUM) { if (v.n == 0) c.mov(0, ZR, true); else c.num(0, v.k == I4 ? (int32_t)v.n : v.n, true); } else { int r = wide(stackKind(b)) ? getWide(v) : get(v); if (b <= U2 && !fits(v, b)) narrow(b, 0, r); else c.mov(0, r, true); } } drop(v); } if (pc + 1 < (int)f.code.size()) c.jump(0x14000000, out); dead = true; return; }
            case 0x8E: { Value v = pop(); int r = get(v); notNull(v, r); drop(v); int d = into(PTR); c.put(0xB9400000 | (W)(engine.length / 4) << 10 | r << 5 | d); result(PTR, d); return; }
            case 0xA3: ldelem((int)a); return; case 0xA4: stelem((int)a); return; case 0x8F: ldelema((int)a); return;
            case 0x7B: ldfld(a, false); return; case 0x7C: ldfld(a, true); return; case 0x7D: stfld(a); return; case 0x7E: case 0x7F: case 0x80: statics(i.op, a); return;
            case 0x71: { Value p = pop(); int r = getWide(p); if (p.k != PTR || p.in != Value::REG) notNull(p, r); else fault(NOTHING_THERE, 0xB4000000 | r); fetch((int)a, p, r, 0); return; }
            case 0x81: { Value v = pop(), p = pop(); if (v.in != Value::BOX && v.in != Value::NUM) get(v); int r = getWide(p); fault(NOTHING_THERE, 0xB4000000 | r); put((int)a, v, r, 0); drop(p); drop(v); return; }
            case 0xFE15: { Value p = pop(); int r = getWide(p); clear(r, 0, size((int)a)); drop(p); return; }
            case 0xFE1C: pushNum(I4, size((int)a)); return;
            case 0x8D: { Value n = pop(); int64_t k = token(a); pushNum(I8, k); getWide(n); st.push_back(n); helper((void *)loop_new, 2, REF, true); return; }
            case 0x28: call(a, false, 0); return; case 0x73: call(a >> 32, true, a & 0xFFFFFFFF); return;
            case 0x7A: { int m = (int)(uint32_t)a, n = f.more.at(m); for (int k = 0; k < n; k++) { int w = f.more.at(m + 1 + k), l = local(w >> 1, w & 1), b = type(l) & 255, r; if (home[l] >= 0) r = home[l]; else { r = take(b); load(b, r, SP, place[l]); } store(b == R4 ? R4 : b == R8 ? R8 : I8, r, STATE, 16 + 8 * k); if (home[l] < 0) give(b, r); }
                c.num(T0, FIRST_THROW + f.throws.at(a >> 32), true); c.put(0xF9000000 | STATE << 5 | T0); c.jump(0x14000000, out); dead = true; return; }
        }
        throw No{"instruction"};
    }
    bool dead = false;
    /// Before a jump that may or may not happen: what is waiting goes to its place; the tested value [v] stays in its register.
    void keepOver(Value &v) { if (v.in == Value::REG) {} settle(); }
    void way(int cond, bool un, int64_t t) { Value b = pop(), a = pop(); if (!st.empty()) settle(); int q = compare(a, b, cond, un); drop(a); drop(b); branch(0x54000000 | q, (int)t); }

    std::vector<W> make() {
        assign(); int n = (int)f.code.size(); at.resize(n + 1); shape.assign(n + 1, -1); prologue();
        for (pc = 0; pc < n; pc++) {
            if (target[pc]) {
                if (!dead) { settle(); int q = pc; pc--; arrive(q); pc = q; }
                st.clear(); freeInt = tempInt; freeFloat = tempFloat; if (shape[pc] >= 0) { auto &k = shapes[shape[pc]]; for (size_t i = 0; i < k.size(); i++) st.push_back({k[i], Value::SLOT, 0, joint(i)}); } else if (true) { shape[pc] = (int)shapes.size(); shapes.push_back({}); }
                c.set(at[pc]); std::fill(sure.begin(), sure.end(), 0); dead = false;
            } else if (dead) continue;
            step(f.code[pc]);
        }
        epilogue();
        for (int k = NOTHING_THERE; k < THROWN; k++) if (!faults[k].from.empty()) { c.set(faults[k]); c.num(T0, k, true); c.put(0xF9000000 | STATE << 5 | T0); c.jump(0x14000000, out); }
        for (auto &l : at) if (!l.from.empty()) throw No{"jump to nowhere"};
        int64_t room = (frame + 15) & ~15ll; c.w[frameFix] = 0xD1000000 | (W)room << 10 | SP << 5 | SP; return c.w;
    }
};

/// How a game's function is entered: its numbers stand in a row, state[2] onward; the answer comes back as one.
std::vector<W> entrance(const Func &f, int &link) {
    Code c; c.put(0xA9BE7BFD); c.put(0xF9000BFC); c.put(0x910003FD); c.mov(STATE, 0, true); int x = 0, d = 0;
    for (int i = 0; i < f.args; i++) { int k = f.types[i + 1] & 255; W off = (W)(2 + i) << 10; if (k == R4) c.put(0xBD400000 | off << 1 | STATE << 5 | d++); else if (k == R8) c.put(0xFD400000 | off | STATE << 5 | d++); else c.put(0xF9400000 | off | STATE << 5 | x++); }
    link = c.here(); c.put(0x94000000); int r = f.types[0] & 255; if (r == R4) c.put(0x1E260000); else if (r == R8) c.put(0x9E660000);
    c.put(0xF9400BFC); c.put(0xA8C27BFD); c.put(0xD65F03C0); return c.w;
}

const char *last = "";
bool compile(Unit &u, int root) {
    std::vector<int> want{u.roots[root]}; std::vector<char> seen(u.funcs.size()); seen[want[0]] = 1; std::vector<W> all; std::vector<std::pair<int, int>> links; std::vector<std::pair<int, int>> starts;
    try {
        for (size_t i = 0; i < want.size(); i++) {
            int g = want[i]; Func &f = u.funcs[g]; if (f.state == 1) continue; if (f.state < 0) throw No{"no code"};
            for (int k : f.calls) if (!seen[k]) { seen[k] = 1; want.push_back(k); }
            std::vector<std::pair<int, int>> l; Maker m(u, f, &l); auto w = m.make(); int at = (int)all.size(); starts.push_back({g, at}); all.insert(all.end(), w.begin(), w.end()); for (auto &x : l) links.push_back({x.first + at, x.second});
        }
    } catch (const No &n) { last = n.why; return false; } catch (const std::exception &) { last = "damaged"; return false; }
    int link; auto e = entrance(u.funcs[u.roots[root]], link); int door = (int)all.size(); all.insert(all.end(), e.begin(), e.end()); links.push_back({door + link, u.roots[root]});
    size_t page = (size_t)sysconf(_SC_PAGESIZE), bytes = (all.size() * 4 + page - 1) / page * page;
    void *p = mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (p == MAP_FAILED) { last = "memory"; return false; }
    W *w = (W *)p; memcpy(w, all.data(), all.size() * 4);
    for (auto &l : links) { int to = -1; for (auto &s : starts) if (s.first == l.second) to = s.second; if (to >= 0) w[l.first] |= (W)(to - l.first) & 0x3FFFFFF; else { int64_t far = ((char *)u.funcs[l.second].at - (char *)(w + l.first)) / 4; if (far < -33554432 || far > 33554431) { last = "too far"; munmap(p, bytes); return false; } w[l.first] |= (W)far & 0x3FFFFFF; } }
    __builtin___clear_cache((char *)p, (char *)p + bytes); if (mprotect(p, bytes, PROT_READ | PROT_EXEC)) { last = "not allowed"; munmap(p, bytes); return false; }
    for (auto &s : starts) { u.funcs[s.first].at = w + s.second; u.funcs[s.first].state = 1; }
    for (size_t k = 0; k < starts.size() && made < 4096; k++) { places[made] = {(uintptr_t)(w + starts[k].second), (uintptr_t)(w + (k + 1 < starts.size() ? starts[k + 1].second : all.size())), u.funcs[starts[k].first].name.c_str()}; __atomic_fetch_add(&made, 1, __ATOMIC_RELEASE); }
    __atomic_store_n(&u.entries[root], (void *)(w + door), __ATOMIC_RELEASE); return true;
}

struct Reader {
    const uint8_t *p, *e; bool bad = false;
    template <class T> T get() { T v{}; if (e - p < (ptrdiff_t)sizeof v) { bad = true; p = e; return v; } memcpy(&v, p, sizeof v); p += sizeof v; return v; }
    int count() { int n = get<int32_t>(); if (n < 0 || n > e - p) { bad = true; return 0; } return n; }
    std::vector<int> list() { std::vector<int> v(count()); for (int &x : v) x = get<int32_t>(); return v; }
    std::string text() { int n = count(); std::string s((const char *)p, n); p += n; return s; }
};
Unit *read(const std::vector<uint8_t> &b) {
    Reader r{b.data(), b.data() + b.size()}; if (r.get<uint32_t>() != 0x31504C55) return nullptr; auto *u = new Unit;
    for (int n = r.count(); n-- > 0;) { Token t; t.kind = r.get<uint8_t>(); u->tokens.push_back(t); }
    for (int n = r.count(); n-- > 0 && !r.bad;) { Func f; f.name = r.text(); f.args = r.get<int32_t>(); f.types = r.list(); f.more = r.list(); f.tokens = r.list(); f.calls = r.list(); f.throws = r.list(); for (int k = r.count(); k-- > 0 && !r.bad;) { Ins i; i.op = r.get<uint16_t>(); i.a = r.get<int64_t>(); f.code.push_back(i); } u->funcs.push_back(std::move(f)); }
    u->roots = r.list(); for (int x : u->roots) r.bad |= x < 0 || x >= (int)u->funcs.size();
    for (auto &f : u->funcs) { r.bad |= f.types.empty() || f.args < 0 || f.args >= (int)f.types.size(); for (int x : f.tokens) r.bad |= x < 0 || x >= (int)u->tokens.size(); for (int x : f.calls) r.bad |= x < 0 || x >= (int)u->funcs.size(); }
    if (r.bad) { delete u; return nullptr; } u->entries.assign(u->roots.size(), nullptr); return u;
}
}  // namespace

/// One of the engine's own functions.
void *unidroid_engine(const char *name) { static Loaded h{"libil2cpp.so"}; if (!h.syms && !dl_iterate_phdr(look, &h)) return nullptr; return find(h, name); }
const char *unidroid_loop_at(uintptr_t place) { for (int k = 0; k < made; k++) if (place >= places[k].from && place < places[k].to) return places[k].name; return nullptr; }

#define API extern "C" __attribute__((visibility("default")))
/// Reads what PcLoops wrote for one of the game's DLLs. The number to call its functions with, or -1.
API intptr_t unidroid_loops_open(const char *path, intptr_t, intptr_t, intptr_t) {
    std::lock_guard<std::mutex> lock(making); if (!engine.ready()) return -2;
    FILE *f = path ? fopen(path, "rb") : nullptr; if (!f) return -1; std::vector<uint8_t> b; uint8_t part[16384]; size_t n; while ((n = fread(part, 1, sizeof part, f)) > 0) b.insert(b.end(), part, part + n); fclose(f);
    Unit *u = read(b); if (!u) return -3; if (units.capacity() == 0) units.reserve(1024); if (units.size() >= 1024) return -1; units.push_back(u); return (intptr_t)(units.size() - 1) << 16;
}
/// Makes the code of one function. [rows]: number and handle of each size and place it needs.
API intptr_t unidroid_loops_ready(intptr_t which, const int64_t *rows, intptr_t n, intptr_t) {
    std::lock_guard<std::mutex> lock(making); Unit &u = *units[which >> 16]; int root = which & 0xFFFF; if (u.entries[root]) return 1;
    bool fine = true; for (intptr_t i = 0; i < n; i++) if (rows[2 * i] >= 0 && rows[2 * i] < (int64_t)u.tokens.size()) fine &= resolve(u.tokens[rows[2 * i]], rows[2 * i + 1]);
    if (!fine) last = "unknown place"; if (fine && compile(u, root)) return 1; __atomic_store_n(&u.entries[root], (void *)1, __ATOMIC_RELEASE); return 0;
}
/// Runs one. state[0]: 0 if all went well.
API intptr_t unidroid_loops_run(intptr_t which, int64_t *state, intptr_t, intptr_t) {
    void *e = __atomic_load_n(&units[which >> 16]->entries[which & 0xFFFF], __ATOMIC_ACQUIRE); if ((uintptr_t)e < 2) { state[0] = e ? NEVER : NOT_READY; return 0; }
    state[0] = 0; return ((intptr_t(*)(int64_t *))e)(state);
}
API const char *unidroid_loops_why() { return last; }
/// For tests without the engine: how lists and texts look there, and who makes lists.
API void unidroid_loops_test(int length, int data, int text, int letters, void *make, void *size) { engine.raw = true; engine.length = length; engine.data = data; engine.text = text; engine.letters = letters; engine.array_new = (decltype(engine.array_new))make; engine.array_element_size = (decltype(engine.array_element_size))size; }
#else
#include <stdint.h>
const char *unidroid_loop_at(uintptr_t) { return nullptr; }
void *unidroid_engine(const char *) { return nullptr; }
#endif
