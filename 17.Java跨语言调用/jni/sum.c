#include "NativeSum.h"

JNIEXPORT jlong JNICALL Java_NativeSum_add(JNIEnv *env, jclass cls, jint a, jint b) {
    return (jlong) a + b;
}
