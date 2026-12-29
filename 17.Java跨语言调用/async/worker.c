#include "worker.h"
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>

struct Job {
    pthread_t thread;
    atomic_int stop;
    Listener listener;
    void *context;
    int32_t count;
    int32_t status;
};

static void *produce(void *arg) {
    Job *job = arg;
    for (int32_t i = 0; i < job->count; ++i) {
        if (atomic_load(&job->stop)) {
            job->status = STOPPED;
            break;
        }
        if (job->listener(i + 1, job->context) != 0) {
            job->status = FAILED;
            break;
        }
    }
    return NULL;
}

API Job *subscribe(Listener listener, void *context, int32_t count) {
    if (!listener || count <= 0) return NULL;
    Job *job = malloc(sizeof *job);
    if (!job) return NULL;
    atomic_init(&job->stop, 0);
    job->listener = listener;
    job->context = context;
    job->count = count;
    job->status = DONE;
    if (pthread_create(&job->thread, NULL, produce, job) != 0) {
        free(job);
        return NULL;
    }
    return job;
}

API void request_stop(Job *job) {
    atomic_store(&job->stop, 1);
}

API int32_t join_unregister(Job *job) {
    if (pthread_join(job->thread, NULL) != 0) return -1;
    int32_t status = job->status;
    free(job);
    return status;
}
