#include "JniStream.h"
#include "stream.h"
#include <stdlib.h>

typedef struct {
    JavaVM *vm;
    jobject receiver;
    jmethodID accept;
    Group *group;
} Binding;
typedef struct { Binding *binding; JNIEnv *env; } Local;

static int32_t send_copy(void *ctx, const uint8_t *src, int32_t n) {
    Local *local = ctx;
    Binding *b = local->binding;
    JNIEnv *env = local->env;
    jint rc = -1;
    jbyteArray copy = (*env)->NewByteArray(env, n);
    if (copy) {
        (*env)->SetByteArrayRegion(env, copy, 0, n, (const jbyte *)src);
        if (!(*env)->ExceptionCheck(env))
            rc = (*env)->CallIntMethod(env, b->receiver, b->accept, copy);
        (*env)->DeleteLocalRef(env, copy);
    }
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
        rc = -1;
    }
    return rc;
}

static void *jni_worker(void *arg) {
    Lane *lane = arg;
    Binding *b = lane->group->context;
    JavaVM *vm = b->vm;
    JNIEnv *env = NULL;
    jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8);
    if (state == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, (void **)&env, NULL) != JNI_OK) {
            fail_group(lane->group);
            return NULL;
        }
    } else if (state != JNI_OK) {
        fail_group(lane->group);
        return NULL;
    }
    Local local = {b, env};
    produce(lane, send_copy, &local);
    if (state == JNI_EDETACHED && (*vm)->DetachCurrentThread(vm) != JNI_OK)
        fail_group(lane->group);
    return NULL;
}

JNIEXPORT jlong JNICALL Java_JniStream_open0
  (JNIEnv *env, jobject self, jint producers, jint count) {
    jclass cls = (*env)->GetObjectClass(env, self);
    if (!cls) return 0;
    jmethodID accept = (*env)->GetMethodID(env, cls, "accept", "([B)I");
    if (!accept) return 0;
    Binding *b = malloc(sizeof *b);
    if (!b) return 0;
    if ((*env)->GetJavaVM(env, &b->vm) != JNI_OK) { free(b); return 0; }
    b->accept = accept;
    b->receiver = (*env)->NewGlobalRef(env, self);
    if (!b->receiver) { free(b); return 0; }
    b->group = launch(NULL, b, producers, count, jni_worker);
    if (!b->group) {
        (*env)->DeleteGlobalRef(env, b->receiver);
        free(b);
        return 0;
    }
    return (jlong)(intptr_t)b;
}

JNIEXPORT void JNICALL Java_JniStream_stop0(JNIEnv *env, jclass cls, jlong h) {
    streams_stop(((Binding *)(intptr_t)h)->group);
}

JNIEXPORT jint JNICALL Java_JniStream_join0(JNIEnv *env, jclass cls, jlong h) {
    Binding *b = (Binding *)(intptr_t)h;
    int rc = streams_join(b->group);
    if (rc >= 0) {
        (*env)->DeleteGlobalRef(env, b->receiver);
        free(b);
    }
    return rc;
}
