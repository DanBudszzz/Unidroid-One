// libunidroidarchive.so: 7z and RAR files, read once from front to back (libarchive, BSD; liblzma, 0BSD). io/GameArchive.kt uses it.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "archive.h"
#include "archive_entry.h"

typedef struct { struct archive* a; struct archive_entry* e; const char** names; int n; char said[300]; } Pack;
#define J(r, name) JNIEXPORT r JNICALL Java_dev_unidroid_io_PackedFile_##name

static void say(Pack* p, const char* what) { const char* s = p->a ? archive_error_string(p->a) : 0; snprintf(p->said, sizeof p->said, "%s", s && *s ? s : what); }

/// The parts of one archive in their order (most have one). Always a handle; error() tells whether it can be read.
J(jlong, open)(JNIEnv* env, jclass c, jobjectArray paths) {
    Pack* p = calloc(1, sizeof *p); p->n = (*env)->GetArrayLength(env, paths); p->names = calloc(p->n + 1, sizeof(char*));
    for (int i = 0; i < p->n; i++) { jstring s = (jstring)(*env)->GetObjectArrayElement(env, paths, i); const char* t = (*env)->GetStringUTFChars(env, s, 0); p->names[i] = strdup(t); (*env)->ReleaseStringUTFChars(env, s, t); }
    p->a = archive_read_new(); archive_read_support_format_7zip(p->a); archive_read_support_format_rar(p->a); archive_read_support_format_rar5(p->a);
    if (archive_read_open_filenames(p->a, p->names, 1 << 18) != ARCHIVE_OK) say(p, "can't be opened");
    return (jlong)p;
}
/// The next file's or folder's name, in UTF-8 (a folder's ends with a slash); null at the end or when something is wrong.
J(jbyteArray, next)(JNIEnv* env, jclass c, jlong h) {
    Pack* p = (Pack*)h; if (p->said[0]) return 0;
    int r = archive_read_next_header(p->a, &p->e);
    if (r == ARCHIVE_EOF) return 0;
    if (archive_read_has_encrypted_entries(p->a) > 0) { snprintf(p->said, sizeof p->said, "password"); return 0; }
    if (r < ARCHIVE_WARN) { say(p, "damaged"); return 0; }
    const char* n = archive_entry_pathname_utf8(p->e); if (!n) n = archive_entry_pathname(p->e); if (!n) n = "?";
    int l = (int)strlen(n), dir = archive_entry_filetype(p->e) == AE_IFDIR && l && n[l - 1] != '/', link = archive_entry_filetype(p->e) == AE_IFLNK || archive_entry_hardlink(p->e) != 0;
    if (link) { n = "/"; l = 1; dir = 0; }      // a name that is never unpacked
    jbyteArray b = (*env)->NewByteArray(env, l + dir); (*env)->SetByteArrayRegion(env, b, 0, l, (const jbyte*)n); if (dir) { jbyte s = '/'; (*env)->SetByteArrayRegion(env, b, l, 1, &s); }
    return b;
}
J(jlong, size)(JNIEnv* env, jclass c, jlong h) { Pack* p = (Pack*)h; return p->e && archive_entry_size_is_set(p->e) ? archive_entry_size(p->e) : -1; }
/// The next bytes of the current file; 0 at its end, -1 when something is wrong.
J(jint, read)(JNIEnv* env, jclass c, jlong h, jbyteArray into) {
    Pack* p = (Pack*)h; if (p->said[0]) return -1; jsize n = (*env)->GetArrayLength(env, into); static __thread char* b; static __thread int m; if (m < n) b = realloc(b, m = n);
    la_ssize_t r = archive_read_data(p->a, b, n);
    if (r < 0) { say(p, "damaged"); if (strstr(p->said, "ncrypt")) snprintf(p->said, sizeof p->said, "password"); return -1; }
    if (r > 0) (*env)->SetByteArrayRegion(env, into, 0, (jsize)r, (const jbyte*)b);
    return (jint)r;
}
J(jstring, error)(JNIEnv* env, jclass c, jlong h) { Pack* p = (Pack*)h; return p->said[0] ? (*env)->NewStringUTF(env, p->said) : 0; }
J(void, close)(JNIEnv* env, jclass c, jlong h) { Pack* p = (Pack*)h; archive_read_free(p->a); for (int i = 0; i < p->n; i++) free((void*)p->names[i]); free(p->names); free(p); }
