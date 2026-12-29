#include "JniLab.h"
#include "lab.h"
#include <stdlib.h>

JNIEXPORT jint JNICALL Java_JniLab_greetBytes
  (JNIEnv *env, jobject self, jbyteArray name, jbyteArray out) {
    jsize n = (*env)->GetArrayLength(env, name);
    jsize capacity = (*env)->GetArrayLength(env, out);
    if (n == 0 || capacity == 0) return -1;
    jbyte *src = (*env)->GetByteArrayElements(env, name, NULL);
    if (!src) return -1;
    jbyte *dst = (*env)->GetByteArrayElements(env, out, NULL);
    jint result = -1;
    if (dst) {
        if (src[n - 1] == 0)
            result = greet((const char *)src, (char *)dst, capacity);
        (*env)->ReleaseByteArrayElements(env, out, dst, 0);
    }
    (*env)->ReleaseByteArrayElements(env, name, src, JNI_ABORT);
    return result;
}

JNIEXPORT void JNICALL Java_JniLab_reverse
  (JNIEnv *env, jobject self, jintArray items) {
    jsize n = (*env)->GetArrayLength(env, items);
    if (n < 2) return;
    jint *data = (*env)->GetIntArrayElements(env, items, NULL);
    if (!data) return;
    reverse_items((int32_t *)data, n);
    (*env)->ReleaseIntArrayElements(env, items, data, 0);
}

JNIEXPORT jobject JNICALL Java_JniLab_change
  (JNIEnv *env, jobject self, jobject input) {
    jclass cls = (*env)->GetObjectClass(env, input);
    if (!cls) return NULL;
    jmethodID x = (*env)->GetMethodID(env, cls, "x", "()I");
    if (!x) return NULL;
    jmethodID y = (*env)->GetMethodID(env, cls, "y", "()D");
    if (!y) return NULL;
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>", "(ID)V");
    if (!ctor) return NULL;
    Point p;
    p.x = (*env)->CallIntMethod(env, input, x);
    if ((*env)->ExceptionCheck(env)) return NULL;
    p.y = (*env)->CallDoubleMethod(env, input, y);
    if ((*env)->ExceptionCheck(env)) return NULL;
    swap_sign(&p);
    return (*env)->NewObject(env, cls, ctor, (jint)p.x, (jdouble)p.y);
}

JNIEXPORT jint JNICALL Java_JniLab_readBox
  (JNIEnv *env, jobject self, jint value) {
    Box *box = box_new(value);
    int32_t result = 0;
    int32_t status = box_read(box, &result);
    box_free(box);
    if (status != 0) {
        jclass error = (*env)->FindClass(env, "java/lang/IllegalStateException");
        if (error) (*env)->ThrowNew(env, error, "box_read failed");
    }
    return result;
}

typedef struct { JNIEnv *env; jobject guard; jmethodID apply; } Callback;

static int32_t call_java(int32_t value, void *context) {
    Callback *cb = context;
    JNIEnv *env = cb->env;
    jint result = (*env)->CallIntMethod(env, cb->guard, cb->apply, (jint)value);
    return (*env)->ExceptionCheck(env) ? -1 : result;
}

JNIEXPORT jlong JNICALL Java_JniLab_visitNative
  (JNIEnv *env, jobject self, jobject guard) {
    jclass cls = (*env)->GetObjectClass(env, guard);
    if (!cls) return -1;
    jmethodID apply = (*env)->GetMethodID(env, cls, "apply", "(I)I");
    if (!apply) return -1;
    Callback cb = {env, guard, apply};
    return visit_three(call_java, &cb);
}
