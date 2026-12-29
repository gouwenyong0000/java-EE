#include <stdint.h>
#include "bench_NativeBench.h"

extern int64_t add(int32_t a, int32_t b);
extern int64_t sum_array(const int32_t *items, int32_t size);

JNIEXPORT jlong JNICALL Java_bench_NativeBench_addNative
  (JNIEnv *env, jclass cls, jint a, jint b) {
    return add(a, b);
}

JNIEXPORT jlong JNICALL Java_bench_NativeBench_sumNative
  (JNIEnv *env, jclass cls, jintArray data) {
    jsize n = (*env)->GetArrayLength(env, data);
    jint *p = (*env)->GetIntArrayElements(env, data, NULL);
    if (p == NULL) return 0; /* Leave the pending exception for Java. */
    int64_t result = sum_array((const int32_t *)p, n);
    (*env)->ReleaseIntArrayElements(env, data, p, JNI_ABORT);
    return result;
}
