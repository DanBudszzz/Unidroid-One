#include "mixer.h"
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <algorithm>
#include <android/log.h>
#include <cmath>
#include <cstdarg>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <dirent.h>
#include <list>
#include <strings.h>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <unordered_map>
extern "C" {
#include "libvgmstream.h"
}
namespace sound {
std::recursive_mutex lock;

// ---- files ------------------------------------------------------------------------------------------------------------
std::string found(const std::string &p) {
    std::string path = p; std::replace(path.begin(), path.end(), '\\', '/'); if (path.compare(0, 7, "file://") == 0) path = path.substr(7);
    if (access(path.c_str(), R_OK) == 0) return path; if (path.empty()) return {};
    std::string done = path[0] == '/' ? "/" : "."; size_t i = 0;
    while (i < path.size()) {
        size_t e = path.find('/', i); if (e == std::string::npos) e = path.size(); std::string part = path.substr(i, e - i); i = e + 1; if (part.empty() || part == ".") continue;
        std::string next = done + (done.back() == '/' ? "" : "/") + part;
        if (access(next.c_str(), F_OK) != 0) { DIR *d = opendir(done.c_str()); if (!d) return {}; std::string hit; while (dirent *x = readdir(d)) if (!strcasecmp(x->d_name, part.c_str())) { hit = x->d_name; break; } closedir(d); if (hit.empty()) return {}; next = done + (done.back() == '/' ? "" : "/") + hit; }
        done = next;
    }
    return done;
}
bool load(const std::string &path, std::vector<uint8_t> &out, int64_t at, int64_t size) {
    FILE *f = fopen(path.c_str(), "rb"); if (!f) return false; fseeko(f, 0, SEEK_END); int64_t all = ftello(f); if (at > all) at = all; if (size < 0 || at + size > all) size = all - at;
    out.resize(size); fseeko(f, at, SEEK_SET); bool ok = fread(out.data(), 1, size, f) == (size_t)size; fclose(f); return ok;
}
int64_t length(const std::string &p) { struct stat t; return stat(p.c_str(), &t) ? 0 : (int64_t)t.st_size; }
std::string File::id() const { char t[96]; snprintf(t, sizeof t, "|%p|%lld|%lld|%d|%llx|%x", (const void *)memory.get(), (long long)at, (long long)size, sub, (unsigned long long)key, subkey); return path + t + kind; }

struct Reading { File f; FILE *file = nullptr; std::string name; std::vector<uint8_t> fixed; bool isKey = false; };
static libstreamfile_t *stream(const File &f, bool key);
static int readSome(void *u, uint8_t *to, int64_t at, int n) {
    auto *r = (Reading *)u; int64_t size = r->isKey ? (int64_t)r->fixed.size() : r->f.size; if (at < 0 || at >= size) return 0; if (n > size - at) n = (int)(size - at);
    if (r->isKey) memcpy(to, r->fixed.data() + at, n); else if (r->f.memory) memcpy(to, r->f.memory->data() + r->f.at + at, n); else { if (!r->file || fseeko(r->file, r->f.at + at, SEEK_SET)) return 0; n = (int)fread(to, 1, n, r->file); }
    return n;
}
static libstreamfile_t *stream(const File &f, bool key) {
    auto *r = new Reading; r->f = f; r->isKey = key; r->name = "sound" + f.kind + (key ? "key" : "");
    if (key) { for (int i = 7; i >= 0; i--) r->fixed.push_back(f.key >> (i * 8) & 0xFF); if (f.subkey) { r->fixed.push_back(f.subkey >> 8); r->fixed.push_back(f.subkey & 0xFF); } }
    else if (!f.memory) { r->file = fopen(f.path.c_str(), "rb"); if (!r->file) { delete r; return nullptr; } }
    auto *s = new libstreamfile_t{}; s->user_data = r; s->read = readSome; s->get_size = [](void *u) { auto *r = (Reading *)u; return r->isKey ? (int64_t)r->fixed.size() : r->f.size; }; s->get_name = [](void *u) { return ((Reading *)u)->name.c_str(); };
    s->open = [](void *u, const char *n) -> libstreamfile_t * { auto *r = (Reading *)u; if (!n) return nullptr; if (r->name == n) return stream(r->f, r->isKey); if (!r->isKey && r->f.key && r->name + "key" == n) return stream(r->f, true); return nullptr; };
    s->close = [](libstreamfile_t *s) { auto *r = (Reading *)s->user_data; if (r->file) fclose(r->file); delete r; delete s; }; return s;
}
static libvgmstream_t *decoder(const File &f, Loop loop) {
    libstreamfile_t *raw = stream(f, false); if (!raw) return nullptr; libstreamfile_t *s = f.memory ? raw : libstreamfile_open_buffered(raw); if (!s) { raw->close(raw); return nullptr; }
    libvgmstream_config_t c{}; c.disable_config_override = true; c.allow_play_forever = true; c.force_sfmt = LIBVGMSTREAM_SFMT_PCM16; if (loop == Loop::ONCE) c.ignore_loop = true; else { c.play_forever = true; if (loop == Loop::WHOLE) c.really_force_loop = true; }
    libvgmstream_t *v = libvgmstream_create(s, f.sub, &c); libstreamfile_close(s); return v;
}

static std::mutex factsLock; static std::unordered_map<std::string, Facts> remembered;
static Facts from(const libvgmstream_format_t *f) { Facts k; k.channels = f->channels; k.rate = f->sample_rate; k.frames = f->stream_samples; k.loops = f->loop_flag; k.loopStart = f->loop_start; k.loopEnd = f->loop_end; return k; }
bool facts(const File &f, Facts &out) {
    std::string id = f.id(); { std::lock_guard<std::mutex> g(factsLock); auto it = remembered.find(id); if (it != remembered.end()) { out = it->second; return out.channels > 0; } }
    Facts k; if (libvgmstream_t *v = decoder(f, Loop::OWN)) { k = from(v->format); libvgmstream_free(v); }
    std::lock_guard<std::mutex> g(factsLock); remembered[id] = k; out = k; return k.channels > 0;
}

// ---- decoding, in a thread of its own ------------------------------------------------------------------------------------
constexpr int RING = 1 << 15, SHORT = RATE * 6; constexpr size_t KEEP = 20u << 20;
struct Pcm { std::vector<int16_t> data; int channels = 0; int64_t frames = 0; };   // a short sound, decoded once
struct Source {
    File file; Loop loop; int64_t from; Facts known; int channels = 1; std::shared_ptr<Pcm> whole;   // either `whole` or the ring
    std::vector<int16_t> ring; std::atomic<int64_t> in{0}, out{0}; std::atomic<bool> end{false}, open{false}, dropped{false}; libvgmstream_t *v = nullptr; int64_t total = -1;
    ~Source() { if (v) libvgmstream_free(v); }
};
static std::mutex workLock; static std::condition_variable work; static std::list<std::weak_ptr<Source>> feeding; static std::deque<std::shared_ptr<Source>> fresh; static bool working = false;
struct Kept { std::shared_ptr<Pcm> pcm; uint64_t used; }; static std::unordered_map<std::string, Kept> kept; static size_t keptBytes = 0; static uint64_t uses = 0; static std::unordered_map<std::string, std::weak_ptr<Pcm>> alive;

/// More than two channels become two: front left and right, the middle and the back softer in both.
static void two(const int16_t *s, int c, int n, int16_t *d) {
    for (int i = 0; i < n; i++, s += c, d += 2) { float l = s[0], r = s[1]; for (int k = 2; k < c; k++) { if (c >= 6 && k == 3) continue; if (k == 2 && c != 4) { l += s[k] * .707f; r += s[k] * .707f; } else if (k & 1) r += s[k] * .707f; else l += s[k] * .707f; } d[0] = (int16_t)std::clamp(l, -32767.f, 32767.f); d[1] = (int16_t)std::clamp(r, -32767.f, 32767.f); }
}
static void begin(Source &s) {
    s.v = decoder(s.file, s.loop); if (!s.v) { s.end = true; s.total = 0; s.open = true; return; }
    if (s.from > 0) { int64_t f = s.from; if (s.known.frames > 0 && s.loop != Loop::OWN) f %= s.known.frames; libvgmstream_seek(s.v, f); }
    if (!s.whole) s.ring.resize((size_t)RING * s.channels); s.open = true;
}
/// Decodes one piece; false if there was nothing to do.
static bool feed(Source &s) {
    if (!s.open) begin(s); if (!s.v || s.end) return false; if (s.in - s.out > RING - 8192) return false;
    if (libvgmstream_render(s.v) < 0) { s.end = true; return true; } auto *d = s.v->decoder; int c = s.v->format->channels, n = d->buf_samples; auto *p = (const int16_t *)d->buf; static thread_local std::vector<int16_t> less;
    if (n > 0) { if (c > 2) { less.resize((size_t)n * 2); two(p, c, n, less.data()); p = less.data(); c = 2; } int64_t w = s.in; for (int i = 0; i < n;) { int at = (int)((w + i) & (RING - 1)), k = std::min(n - i, RING - at); memcpy(&s.ring[(size_t)at * c], p + (size_t)i * c, (size_t)k * c * 2); i += k; } s.in = w + n; }
    if (d->done) { s.end = true; libvgmstream_free(s.v); s.v = nullptr; } return true;
}
static std::shared_ptr<Pcm> decodeWhole(const File &f, const Facts &k) {
    auto r = std::make_shared<Pcm>(); libvgmstream_t *v = decoder(f, Loop::ONCE); r->channels = std::min(k.channels, 2); if (!v) return r; r->data.reserve((size_t)k.frames * r->channels); std::vector<int16_t> less;
    while (libvgmstream_render(v) >= 0) { auto *d = v->decoder; int c = v->format->channels, n = d->buf_samples; auto *p = (const int16_t *)d->buf; if (c > 2) { less.resize((size_t)n * 2); two(p, c, n, less.data()); p = less.data(); } r->data.insert(r->data.end(), p, p + (size_t)n * r->channels); if (d->done || r->data.size() > (size_t)SHORT * 8) break; }
    libvgmstream_free(v); r->frames = r->channels ? r->data.size() / r->channels : 0; return r;
}
static void worker() {
    std::unique_lock<std::mutex> g(workLock);
    for (;;) {
        bool busy = false;
        while (!fresh.empty()) {
            auto s = fresh.front(); fresh.pop_front(); busy = true;
            if (s->known.frames > 0 && s->known.frames <= SHORT) {   // short: decoded once and kept, whoever plays it next has it at once
                std::string id = s->file.id(); auto it = kept.find(id); std::shared_ptr<Pcm> p = it != kept.end() ? it->second.pcm : alive[id].lock();
                if (!p) { g.unlock(); p = decodeWhole(s->file, s->known); g.lock(); alive[id] = p; }
                if (it = kept.find(id); it == kept.end()) { kept[id] = {p, ++uses}; keptBytes += p->data.size() * 2; while (keptBytes > KEEP && kept.size() > 1) { auto old = std::min_element(kept.begin(), kept.end(), [](auto &a, auto &b) { return a.second.used < b.second.used; }); keptBytes -= old->second.pcm->data.size() * 2; kept.erase(old); } } else it->second.used = ++uses;
                s->channels = std::max(1, p->channels); s->whole = p; s->total = p->frames; s->open = true;
            } else feeding.push_back(s);
        }
        std::vector<std::pair<int64_t, std::shared_ptr<Source>>> now; for (auto it = feeding.begin(); it != feeding.end();) { auto s = it->lock(); if (!s || s->dropped || (s->end && s->open)) { it = feeding.erase(it); continue; } now.push_back({s->in - s->out, s}); ++it; }   // (how full it is changes while it plays: sorted by one look at it)
        g.unlock(); std::sort(now.begin(), now.end(), [](auto &a, auto &b) { return a.first < b.first; }); for (auto &[full, s] : now) if (feed(*s)) { busy = true; if (s->in - s->out > 6000) break; } now.clear(); g.lock();
        if (!busy && fresh.empty()) work.wait_for(g, std::chrono::milliseconds(20));
    }
}
bool Voice::ready() const { auto &s = *source; return s.open && (s.whole || s.end || s.in - s.out >= 4800); }
V prepare(const File &f, Loop loop, int64_t from) {
    auto v = std::make_shared<Voice>(); auto s = std::make_shared<Source>(); s->file = f; s->loop = loop; s->from = from; if (!facts(f, s->known)) { v->finished = true; s->end = true; s->open = true; }
    if (loop == Loop::OWN && !s->known.loops) s->loop = Loop::ONCE; s->channels = std::clamp(s->known.channels, 1, 2); v->known = s->known; v->source = s; if (v->known.rate <= 0) v->known.rate = RATE; v->heard = from; if (v->known.channels == 1) v->gain[0][1] = 1;
    if (!v->finished) { std::lock_guard<std::mutex> g(workLock); if (!working) { working = true; std::thread(worker).detach(); } fresh.push_back(s); work.notify_one(); }
    if (s->known.frames > 0 && s->known.frames <= SHORT) v->at = (double)from; return v;
}

// ---- mixing ---------------------------------------------------------------------------------------------------------------
static std::vector<V> playing; static std::vector<std::function<void(int)>> hooks; static std::atomic<int64_t> now{0}; static std::atomic<bool> quiet{false}; static std::atomic<float> loud{0}; static std::atomic<int> count{0};
static std::atomic<int64_t> mixedAt{0}; static int64_t nanos() { return std::chrono::steady_clock::now().time_since_epoch().count(); }
int64_t clock() { return now; }
int64_t audible() { static std::atomic<int64_t> last{0}; int64_t c = now, t = quiet ? 0 : (nanos() - mixedAt) * (RATE / 1000) / 1000000, a = std::max<int64_t>(0, c - 3 * BLOCK + std::clamp<int64_t>(t, 0, 2 * BLOCK)), l = last; while (a > l && !last.compare_exchange_weak(l, a)) { } return std::max(a, l); }
 float loudness() { return loud; } int voices() { return count; }
void play(const V &v) { open(); std::lock_guard<std::recursive_mutex> g(lock); if (v && std::find(playing.begin(), playing.end(), v) == playing.end()) playing.push_back(v); }
void every(std::function<void(int)> f) { std::lock_guard<std::recursive_mutex> g(lock); hooks.push_back(std::move(f)); }

/// One frame of the sound between two of its own; false when it is over. `gap`: it isn't decoded yet.
struct Reader2 {
    Source &s; int c; const int16_t *d; int64_t frames, a, b; bool loops;
    explicit Reader2(Voice &v) : s(*v.source), c(s.channels), d(s.whole ? s.whole->data.data() : s.ring.data()), frames(s.whole ? s.whole->frames : 0), a(0), b(frames), loops(false) {
        if (s.whole && s.loop != Loop::ONCE && frames > 0) { loops = true; if (s.loop == Loop::OWN && s.known.loopEnd > s.known.loopStart) { a = s.known.loopStart; b = std::min(s.known.loopEnd, frames); } }
    }
};
static void one(Voice &v, float (*to)[2], float (*target)[2], int64_t start, int n, bool stopping) {
    if (v.finished) return; int first = 0; if (!v.started) { if (v.begin >= start + n) return; if (!v.source->open) return; first = (int)std::max<int64_t>(0, v.begin - start); }
    Reader2 r(v); double step = (double)v.speed * v.known.rate / RATE; if (!v.started) { v.started = true; memcpy(v.was, target, sizeof v.was); }
    int stopAt = n; if (stopping && v.fading < 0) { int64_t at = v.endAt > start ? v.endAt - start : first; if (at < n) { stopAt = (int)at; v.fading = v.fade; } }
    float g[2][2], add[2][2]; for (int i = 0; i < 2; i++) for (int k = 0; k < 2; k++) { g[i][k] = v.was[i][k]; add[i][k] = (target[i][k] - g[i][k]) / n; } memcpy(v.was, target, sizeof v.was);
    float most = 0; for (int i = 0; i < 2; i++) for (int k = 0; k < 2; k++) most = std::max({most, fabsf(g[i][k]), fabsf(target[i][k])});
    if (most < .0003f && v.fading < 0 && !stopping) {   // not to be heard (far away, turned down): it only goes on
        int64_t go = n - first; double to = v.at + step * go; if (r.s.whole) { if (r.loops && r.b > r.a) { while (to >= r.b) to -= (double)(r.b - r.a); } else if (to >= r.frames) v.finished = true; v.at = to; v.heard = (int64_t)to; v.peak = 0; return; }
    }
    float top = 0; double at = v.at; int64_t base = r.s.whole ? 0 : r.s.out.load(); const int64_t have = r.s.whole ? 0 : r.s.in.load(); bool ended = r.s.end;
    for (int i = first; i < n; i++) {
        float fade = 1; if (v.fading >= 0 && i >= stopAt) { fade = (float)(v.fading - (i - stopAt)) / v.fade; if (fade <= 0) { v.finished = true; break; } }
        int64_t p = (int64_t)at; float q = (float)(at - p); const int16_t *x, *y;
        if (r.s.whole) { if (r.loops) { if (p >= r.b) { int64_t l = r.b - r.a; if (l <= 0) { v.finished = true; break; } at -= (double)((p - r.b) / l + 1) * l; p = (int64_t)at; } } else if (p >= r.frames) { v.finished = true; break; } int64_t e = p + 1; if (e >= (r.loops ? r.b : r.frames)) e = r.loops ? r.a : p; x = r.d + p * r.c; y = r.d + e * r.c; }
        else { if (base + p + 1 >= have) { if (ended && base + p >= have - 1) v.finished = true; break; } x = r.d + ((base + p) & (RING - 1)) * r.c; y = r.d + ((base + p + 1) & (RING - 1)) * r.c; }
        float l = (x[0] + (y[0] - x[0]) * q) * fade; for (int k = 0; k < 2; k++) to[i][k] += l * (g[0][k] + add[0][k] * i); top = std::max(top, fabsf(l));
        if (r.c > 1) { float o = (x[1] + (y[1] - x[1]) * q) * fade; for (int k = 0; k < 2; k++) to[i][k] += o * (g[1][k] + add[1][k] * i); }
        at += step;
    }
    if (v.fading >= 0) { v.fading -= n - stopAt; if (v.fading <= 0) v.finished = true; }
    v.peak = top / 32768 * std::max(fabsf(target[0][0]), fabsf(target[0][1]));
    if (r.s.whole) { v.at = at; v.heard = (int64_t)at; } else { int64_t used = (int64_t)at; v.at = at - used; r.s.out = base + used; v.heard += used; if (v.known.frames > 0 && r.s.loop != Loop::ONCE) { int64_t e = r.s.loop == Loop::OWN && v.known.loopEnd > 0 ? v.known.loopEnd : v.known.frames, a = r.s.loop == Loop::OWN ? v.known.loopStart : 0; if (e > a && v.heard >= e) v.heard -= e - a; } }
}
static std::atomic<float> loudest{0};   // since the app asked last, for the log of the run
static void mix(int16_t *out, int n) {
    static float sum[BLOCK][2]; struct Job { V v; float gain[2][2]; bool stopping; }; static std::vector<Job> jobs; memset(sum, 0, sizeof sum); int64_t start = now;
    if (!quiet) {
        { std::lock_guard<std::recursive_mutex> g(lock); for (auto &h : hooks) h(n); for (auto &v : playing) if (v->ending && (v->paused || !v->started)) if (v->paused || v->endAt <= start) v->finished = true; playing.erase(std::remove_if(playing.begin(), playing.end(), [](const V &v) { if (v->finished) v->source->dropped = true; return v->finished.load(); }), playing.end());
          for (auto &v : playing) if (!v->paused) { Job j{v, {}, v->ending}; memcpy(j.gain, v->gain, sizeof j.gain); if (v->known.channels == 1) j.gain[1][0] = j.gain[1][1] = 0; jobs.push_back(std::move(j)); } count = (int)playing.size(); }
        for (auto &j : jobs) one(*j.v, sum, j.gain, start, n, j.stopping); jobs.clear(); mixedAt = nanos(); now = start + n;
    }
    float top = 0; static float hold = 1;   // too loud together: everything gets softer for a moment instead of crackling
    for (int i = 0; i < n; i++) { float a = std::max(fabsf(sum[i][0]), fabsf(sum[i][1])); top = std::max(top, a); if (a * hold > 32000) hold = 32000 / a; else hold = std::min(1.f, hold + 1.f / (RATE / 2)); out[i * 2] = (int16_t)lrintf(sum[i][0] * hold); out[i * 2 + 1] = (int16_t)lrintf(sum[i][1] * hold); }
    loud = std::max(top / 32768, loud * .9f); if (top / 32768 > loudest) loudest = top / 32768; work.notify_one();
}

// ---- where it goes ---------------------------------------------------------------------------------------------------------
static int16_t blocks[4][BLOCK * 2]; static int which = 0; static SLPlayItf player;
static bool device() {
    SLObjectItf e, m, p; SLEngineItf en; SLAndroidSimpleBufferQueueItf q; if (slCreateEngine(&e, 0, nullptr, 0, nullptr, nullptr) || (*e)->Realize(e, SL_BOOLEAN_FALSE) || (*e)->GetInterface(e, SL_IID_ENGINE, &en)) return false;
    if ((*en)->CreateOutputMix(en, &m, 0, nullptr, nullptr) || (*m)->Realize(m, SL_BOOLEAN_FALSE)) return false;
    SLDataLocator_AndroidSimpleBufferQueue l{SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 4}; SLDataFormat_PCM f{SL_DATAFORMAT_PCM, 2, SL_SAMPLINGRATE_48, SL_PCMSAMPLEFORMAT_FIXED_16, SL_PCMSAMPLEFORMAT_FIXED_16, SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT, SL_BYTEORDER_LITTLEENDIAN}; SLDataSource s{&l, &f}; SLDataLocator_OutputMix o{SL_DATALOCATOR_OUTPUTMIX, m}; SLDataSink k{&o, nullptr};
    const SLInterfaceID ids[] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE, SL_IID_ANDROIDCONFIGURATION}; const SLboolean need[] = {SL_BOOLEAN_TRUE, SL_BOOLEAN_FALSE}; if ((*en)->CreateAudioPlayer(en, &p, &s, &k, 2, ids, need)) return false;
    SLAndroidConfigurationItf c; if (!(*p)->GetInterface(p, SL_IID_ANDROIDCONFIGURATION, &c)) { SLint32 t = SL_ANDROID_STREAM_MEDIA; (*c)->SetConfiguration(c, SL_ANDROID_KEY_STREAM_TYPE, &t, sizeof t); }
    if ((*p)->Realize(p, SL_BOOLEAN_FALSE) || (*p)->GetInterface(p, SL_IID_PLAY, &player) || (*p)->GetInterface(p, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &q)) return false;
    (*q)->RegisterCallback(q, [](SLAndroidSimpleBufferQueueItf q, void *) { int16_t *b = blocks[which++ & 3]; mix(b, BLOCK); (*q)->Enqueue(q, b, sizeof blocks[0]); }, nullptr);
    for (int i = 0; i < 3; i++) (*q)->Enqueue(q, blocks[which++ & 3], sizeof blocks[0]); return !(*player)->SetPlayState(player, SL_PLAYSTATE_PLAYING);
}
/// Without a device, by the clock: into a file for tests (UNIDROID_SOUND), or nowhere, so that a game still sees its music go on.
static void clockwork(std::string file) {
    FILE *f = file.empty() ? nullptr : fopen(file.c_str(), "wb"); if (f) { uint32_t h[11] = {0x46464952, 0xFFFFFFFF, 0x45564157, 0x20746d66, 16, 0x00020001, RATE, RATE * 4, 0x00100004, 0x61746164, 0xFFFFFFFF}; fwrite(h, 1, 44, f); }
    auto next = std::chrono::steady_clock::now(); int16_t b[BLOCK * 2]; for (int i = 0;; i++) { mix(b, BLOCK); if (f && !quiet) { fwrite(b, 1, sizeof b, f); if (i % 50 == 0) fflush(f); } next += std::chrono::milliseconds(10); auto t = std::chrono::steady_clock::now(); if (next < t - std::chrono::milliseconds(200)) next = t; std::this_thread::sleep_until(next); }
}
void open() {
    static std::once_flag once; std::call_once(once, [] { libvgmstream_set_log(LIBVGMSTREAM_LOG_LEVEL_NONE, nullptr); const char *t = getenv("UNIDROID_SOUND"); if (t && !strcmp(t, "-")) return; /* a test mixes by itself */ if (t && *t) std::thread(clockwork, std::string(t)).detach(); else if (!device()) std::thread(clockwork, std::string()).detach(); });
}
void pause(bool on, int who) {
    static std::mutex m; static int by = 0; std::lock_guard<std::mutex> g(m); by = on ? by | who : by & ~who; if (quiet == (by != 0)) return; quiet = by != 0; if (player) (*player)->SetPlayState(player, by ? SL_PLAYSTATE_PAUSED : SL_PLAYSTATE_PLAYING);
}
void say(const char *form, ...) { char t[400]; va_list a; va_start(a, form); vsnprintf(t, sizeof t, form, a); va_end(a); __android_log_print(ANDROID_LOG_INFO, "UnidroidSound", "%s", t); }
int most() { return (int)(loudest.exchange(0) * 1000); }
}
extern "C" __attribute__((visibility("default"))) void Java_dev_unidroid_runtime_GameLibraries_hush(void *, void *, uint8_t on) { sound::pause(on, sound::BY_APP); }
extern "C" __attribute__((visibility("default"))) int32_t Java_dev_unidroid_runtime_GameLibraries_loudest(void *, void *) { return sound::most(); }
