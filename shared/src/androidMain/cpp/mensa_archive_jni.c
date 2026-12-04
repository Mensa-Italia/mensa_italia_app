/*
 * Il ponte JNI verso mensa_archive.h, per NativeArchive.android.kt.
 * Un handle e' il puntatore a mensa_archive passato come long.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "mensa_archive.h"

#define EXPORT __attribute__((visibility("default")))
#define FN(name) Java_it_mensa_shared_archive_NativeArchiveJni_##name

static mensa_archive *handle(jlong h) { return (mensa_archive *)(intptr_t)h; }

EXPORT JNIEXPORT jlong JNICALL FN(open)(JNIEnv *env, jclass cls, jstring path, jobjectArray error) {
    const char *cpath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cpath == NULL) return 0;
    char message[512];
    message[0] = '\0';
    mensa_archive *archive = mensa_archive_open(cpath, message, sizeof(message));
    (*env)->ReleaseStringUTFChars(env, path, cpath);
    if (archive == NULL && error != NULL && (*env)->GetArrayLength(env, error) > 0) {
        (*env)->SetObjectArrayElement(env, error, 0, (*env)->NewStringUTF(env, message));
    }
    return (jlong)(intptr_t)archive;
}

/*
 * Riempie info = [tipo, cifrata] e size = [dimensione]; torna il nome della
 * voce, o NULL a fine archivio. Su errore torna NULL e info[0] = -1.
 */
EXPORT JNIEXPORT jbyteArray JNICALL FN(next)(JNIEnv *env, jclass cls, jlong h, jintArray info, jlongArray size) {
    const char *name = NULL;
    int type = 0;
    int64_t bytes = 0;
    int encrypted = 0;
    int rc = mensa_archive_next(handle(h), &name, &type, &bytes, &encrypted);
    jint out[2] = { rc < 0 ? -1 : type, encrypted };
    (*env)->SetIntArrayRegion(env, info, 0, 2, out);
    if (rc != 1) return NULL;
    jlong sz = (jlong)bytes;
    (*env)->SetLongArrayRegion(env, size, 0, 1, &sz);
    /* I byte UTF-8 cosi' come sono: NewStringUTF vuole il "modified UTF-8"
     * di Java e su caratteri fuori dal piano base sbaglierebbe. */
    size_t length = 0;
    while (name[length] != '\0') length++;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)length);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (const jbyte *)name);
    return result;
}

EXPORT JNIEXPORT jint JNICALL FN(read)(JNIEnv *env, jclass cls, jlong h, jbyteArray buffer, jint offset, jint length) {
    jbyte *bytes = (*env)->GetByteArrayElements(env, buffer, NULL);
    if (bytes == NULL) return -1;
    int64_t n = mensa_archive_read(handle(h), bytes + offset, (size_t)length);
    (*env)->ReleaseByteArrayElements(env, buffer, bytes, n > 0 ? 0 : JNI_ABORT);
    return (jint)n;
}

EXPORT JNIEXPORT jstring JNICALL FN(error)(JNIEnv *env, jclass cls, jlong h) {
    return (*env)->NewStringUTF(env, mensa_archive_error(handle(h)));
}

EXPORT JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jclass cls, jlong h) {
    mensa_archive_close(handle(h));
}
