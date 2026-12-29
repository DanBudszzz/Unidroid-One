// Where a function of one of the app's own libraries is, for the games' code (GameLibraries.kt says which libraries, and why).
#if __has_include(<jni.h>) && !defined(NO_JNI)
#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>
extern "C" JNIEXPORT jlong JNICALL Java_dev_unidroid_runtime_GameLibraries_find(JNIEnv *env, jclass, jstring library, jstring function) {
    const char *l = env->GetStringUTFChars(library, nullptr), *f = env->GetStringUTFChars(function, nullptr);
    void *open = l ? dlopen(l, RTLD_NOW) : nullptr, *at = open && f ? dlsym(open, f) : nullptr;
    if (l) env->ReleaseStringUTFChars(library, l); if (f) env->ReleaseStringUTFChars(function, f);
    return (jlong)at;
}

// Calls any such function with whatever numbers it takes: the engine can only hand over four. a[0..15] are whole numbers and
// addresses, a[16..23] fractions; on 64-bit ARM the two travel in registers of their own, and what a function doesn't take it
// never looks at. [fraction]: the answer is one too, and comes back as its bits.
extern "C" __attribute__((visibility("default"))) intptr_t unidroid_call(void *f, const intptr_t *a, intptr_t fraction) {
    typedef intptr_t I; typedef double F; F d[8]; memcpy(d, a + 16, sizeof d);
#define NUMBERS a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10], a[11], a[12], a[13], a[14], a[15], d[0], d[1], d[2], d[3], d[4], d[5], d[6], d[7]
    if (!fraction) return ((I (*)(I, I, I, I, I, I, I, I, I, I, I, I, I, I, I, I, F, F, F, F, F, F, F, F))f)(NUMBERS);
    F r = ((F (*)(I, I, I, I, I, I, I, I, I, I, I, I, I, I, I, I, F, F, F, F, F, F, F, F))f)(NUMBERS); I bits; memcpy(&bits, &r, sizeof bits); return bits;
}
#endif
