// What a game was doing when it stopped by itself, or when it no longer answers. The engine reads a game's code instruction by
// instruction, so it knows at any moment which of the game's functions it is in; when Android is about to end the game over a
// mistake in machine code, those names are written into a file first. From them the app (player/Rescue.kt) decides what to do
// differently at the next start. While a game runs well nothing here costs anything.
//
// The file, a line each:  stopped <signal> <address>   thread <name>   in <library> <place>   from <library> <place> (the callers)
//                         loop <name> (code made by loops.cpp)          game <DLL>|<class>|<function>|<kinds of its parameters>
#if __has_include(<jni.h>) && !defined(NO_JNI)
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

/// The name of the loop whose machine code is at this place, or nothing (loops.cpp).
const char *unidroid_loop_at(uintptr_t place);
/// One of the engine's functions; Android itself doesn't find them from here (loops.cpp).
void *unidroid_engine(const char *name);

namespace {
const int KINDS[] = { SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT, SIGTRAP };
char stopped[768], stuck[768]; pthread_t game; bool known = false; int busy = 0; volatile int32_t beats = 0; int out = -1;
stack_t aside;   // a function that calls itself for ever leaves no room on its own stack

struct Frame { const void *method; };   // the engine's own record of a call; the function is its first entry
struct {
    void (*walk)(void (*)(const Frame *, void *), void *); void *(*owner)(const void *); const char *(*name)(const void *); uint32_t (*count)(const void *); const void *(*param)(const void *, uint32_t); int (*kind)(const void *);
    const char *(*cname)(void *), *(*cspace)(void *); void *(*outer)(void *), *(*image)(void *); const char *(*iname)(void *); void *(*current)();
} il2cpp;

void put(const char *s) { if (out >= 0 && s) (void)!write(out, s, strlen(s)); }
void number(uint64_t v, int base) { char b[24]; int n = 23; b[n] = 0; do { b[--n] = "0123456789abcdef"[v % base]; v /= base; } while (v && n); put(b + n); }

struct Place { uintptr_t at; const char *name; uintptr_t base; };
int within(dl_phdr_info *i, size_t, void *to) {
    auto &p = *(Place *)to;
    for (int k = 0; k < i->dlpi_phnum; k++) { auto &h = i->dlpi_phdr[k]; if (h.p_type == PT_LOAD && p.at >= i->dlpi_addr + h.p_vaddr && p.at < i->dlpi_addr + h.p_vaddr + h.p_memsz) { const char *s = i->dlpi_name ? strrchr(i->dlpi_name, '/') : nullptr; p.name = s ? s + 1 : i->dlpi_name; p.base = i->dlpi_addr; return 1; } }
    return 0;
}
void place(const char *what, uintptr_t at) {
    if (const char *l = unidroid_loop_at(at)) { put("loop "); put(l); put("\n"); return; }
    Place p{at, nullptr, 0}; dl_iterate_phdr(within, &p); put(what); put(p.name && *p.name ? p.name : "?"); put(" "); number(p.name ? at - p.base : at, 16); put("\n");
}
bool readable(uintptr_t from, void *to, size_t n) { iovec a{to, n}, b{(void *)from, n}; return from && !(from & 7) && syscall(SYS_process_vm_readv, getpid(), &a, 1, &b, 1, 0) == (long)n; }

void outer(void *c) { if (void *o = il2cpp.outer(c)) { outer(o); put("/"); } else if (const char *s = il2cpp.cspace(c)) if (*s) { put(s); put("."); } put(il2cpp.cname(c)); }
void frame(const Frame *f, void *) {
    if (!f || !f->method) return; void *c = il2cpp.owner(f->method); if (!c) return; void *i = il2cpp.image(c);
    put("game "); put(i ? il2cpp.iname(i) : "?"); put("|"); outer(c); put("|"); put(il2cpp.name(f->method)); put("|");
    for (uint32_t k = 0, n = il2cpp.count(f->method); k < n; k++) { if (k) put(","); number((uint64_t)il2cpp.kind(il2cpp.param(f->method, k)), 10); }
    put("\n");
}
void functions() { if (il2cpp.walk && il2cpp.current && il2cpp.current()) il2cpp.walk(frame, nullptr); }

void ended(int n, siginfo_t *i, void *context) {
    signal(SIGALRM, SIG_DFL); alarm(4);   // whatever goes wrong in here: it ends
    int me = gettid(), first = 0;
    if (!__atomic_compare_exchange_n(&busy, &first, me, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST)) { if (first == me) { put("cut\n"); fsync(out); kill(getpid(), SIGKILL); } for (;;) pause(); }   // again in here, or another thread's turn
    out = open(stopped, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    put("stopped "); number((uint64_t)n, 10); put(" "); number((uint64_t)(uintptr_t)i->si_addr, 16); put("\n");
    char t[20] = {0}; prctl(PR_GET_NAME, t); put("thread "); put(t); put("\n");
#if defined(__aarch64__)
    auto &m = ((ucontext_t *)context)->uc_mcontext; place("in ", m.pc); uintptr_t link[2] = { m.regs[29], m.regs[30] };
    if (link[1]) place("from ", link[1]);
    for (int k = 0; k < 24; k++) { uintptr_t next[2]; if (!readable(link[0], next, sizeof next) || !next[1]) break; if (next[1] != link[1]) place("from ", next[1]); if (next[0] <= link[0]) break; link[0] = next[0]; link[1] = next[1]; }
#endif
    functions(); put("end\n"); if (out >= 0) fsync(out);
    __android_log_print(ANDROID_LOG_ERROR, "Unidroid", "the game stopped by itself, signal %d in thread %s; written to %s", n, t, stopped);
    kill(getpid(), SIGKILL); for (;;) pause();   // without Android's own window about it: the app says it in its words
}

// ---- a game that no longer answers ----
volatile sig_atomic_t told = 0;
void asked(int, siginfo_t *, void *) { int e = errno; put("sample\n"); functions(); told = 1; errno = e; }
template <class T> void of(T &f, const char *n) { f = (T)unidroid_engine(n); }
}  // namespace

/// Called on the engine's thread before any of the game's code runs. [folder]: where the files go. The answer is where the game's
/// side counts its pictures: as long as that number changes, the game answers.
extern "C" JNIEXPORT jlong JNICALL Java_dev_unidroid_runtime_GameWatch_start(JNIEnv *env, jclass, jstring where) {
    const char *folder = env->GetStringUTFChars(where, nullptr); snprintf(stopped, sizeof stopped, "%s/stopped.txt", folder); snprintf(stuck, sizeof stuck, "%s/stuck.txt", folder); env->ReleaseStringUTFChars(where, folder);
    unlink(stopped); unlink(stuck); game = pthread_self(); known = true;
    of(il2cpp.walk, "il2cpp_current_thread_walk_frame_stack"); of(il2cpp.owner, "il2cpp_method_get_class"); of(il2cpp.name, "il2cpp_method_get_name"); of(il2cpp.count, "il2cpp_method_get_param_count"); of(il2cpp.param, "il2cpp_method_get_param");
    of(il2cpp.kind, "il2cpp_type_get_type"); of(il2cpp.cname, "il2cpp_class_get_name"); of(il2cpp.cspace, "il2cpp_class_get_namespace"); of(il2cpp.outer, "il2cpp_class_get_declaring_type"); of(il2cpp.image, "il2cpp_class_get_image");
    of(il2cpp.iname, "il2cpp_image_get_name"); of(il2cpp.current, "il2cpp_thread_current");
    if (!(il2cpp.owner && il2cpp.name && il2cpp.count && il2cpp.param && il2cpp.kind && il2cpp.cname && il2cpp.cspace && il2cpp.outer && il2cpp.image && il2cpp.iname)) il2cpp.walk = nullptr;
    static char room[128 << 10]; stack_t had; if (!sigaltstack(nullptr, &had) && (had.ss_flags & SS_DISABLE || had.ss_size < 64 << 10)) { aside.ss_sp = room; aside.ss_size = sizeof room; sigaltstack(&aside, nullptr); }
    struct sigaction a; memset(&a, 0, sizeof a); a.sa_sigaction = ended; a.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_NODEFER; for (int k : KINDS) sigaction(k, &a, nullptr);
    return (jlong)(intptr_t)&beats;
}
extern "C" JNIEXPORT jint JNICALL Java_dev_unidroid_runtime_GameWatch_beats(JNIEnv *, jclass) { return known ? beats : -1; }
/// What the engine's thread is doing, looked at a few times in a row. Only for a game that is about to be closed: it may not go on after this.
extern "C" JNIEXPORT jint JNICALL Java_dev_unidroid_runtime_GameWatch_look(JNIEnv *, jclass) {
    if (!known || !il2cpp.walk) return 0; int kind = SIGRTMIN + 5, n = 0; out = open(stuck, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    struct sigaction a; memset(&a, 0, sizeof a); a.sa_sigaction = asked; a.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESTART; sigaction(kind, &a, nullptr);
    for (int k = 0; k < 8; k++) { told = 0; if (pthread_kill(game, kind)) break; for (int w = 0; w < 100 && !told; w++) usleep(2000); if (!told) break; n++; usleep(37000); }
    put("end\n"); if (out >= 0) fsync(out); return n;
}
#else
#include <stdint.h>
#endif
