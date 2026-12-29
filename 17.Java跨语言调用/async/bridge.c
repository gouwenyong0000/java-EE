#include "JniSession.h"
#include "worker.h"
#include <stdlib.h>

typedef struct {
    JavaVM *vm;
    jobject receiver;
    jmethodID dispatch;
    Job *job;
} Binding;

static int32_t forward(int32_t event, void *context) {
    Binding *b = context;
    JavaVM *vm = b->vm;
    JNIEnv *env = NULL;
    jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8);
    if (state == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, (void **)&env, NULL) != JNI_OK) return -1;
    } else if (state != JNI_OK) {
        return -1;
    }

    jint rc = (*env)->CallIntMethod(env, b->receiver, b->dispatch, (jint)event);
    if ((*env)->ExceptionCheck(env)) {
        /* Unexpected JNI failure outside the Java guard. */
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
        rc = -1;
    }
    if (state == JNI_EDETACHED && (*vm)->DetachCurrentThread(vm) != JNI_OK) return -1;
    return rc;
}

JNIEXPORT jlong JNICALL Java_JniSession_subscribe
  (JNIEnv *env, jobject receiver, jint count) {
    jclass cls = (*env)->GetObjectClass(env, receiver);
    if (!cls) return 0;
    jmethodID method = (*env)->GetMethodID(env, cls, "dispatch", "(I)I");
    if (!method) return 0;
    Binding *b = malloc(sizeof *b);
    if (!b) return 0;
    if ((*env)->GetJavaVM(env, &b->vm) != JNI_OK) {
        free(b);
        return 0;
    }
    b->dispatch = method;
    b->receiver = (*env)->NewGlobalRef(env, receiver);
    if (!b->receiver) {
        free(b);
        return 0;
    }
    b->job = subscribe(forward, b, count);
    if (!b->job) {
        (*env)->DeleteGlobalRef(env, b->receiver);
        free(b);
        return 0;
    }
    return (jlong)(intptr_t)b;
}

JNIEXPORT void JNICALL Java_JniSession_stop
  (JNIEnv *env, jclass cls, jlong handle) {
    Binding *b = (Binding *)(intptr_t)handle;
    request_stop(b->job);
}

JNIEXPORT jint JNICALL Java_JniSession_join
  (JNIEnv *env, jclass cls, jlong handle) {
    Binding *b = (Binding *)(intptr_t)handle;
    int32_t status = join_unregister(b->job);
    if (status >= 0) {
        (*env)->DeleteGlobalRef(env, b->receiver);
        free(b);
    }
    return status;
}
