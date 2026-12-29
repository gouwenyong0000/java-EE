#ifndef STREAM_H
#define STREAM_H
#include <stdint.h>
#include <stdatomic.h>
#include <pthread.h>
#ifdef _WIN32
#define API __declspec(dllexport)
#else
#define API
#endif

#define WIDTH 64
#define LIMIT 16
typedef int32_t (*Emit)(const uint8_t *data, int32_t size);
typedef struct Group Group;
typedef struct {
    Group *group;
    int id;
    pthread_t thread;
} Lane;
struct Group {
    Lane lanes[LIMIT];
    int started, joined, count;
    atomic_int stop, failed;
    Emit emit;
    void *context;
};

API Group *streams_open(Emit emit, int32_t producers, int32_t count);
API void streams_stop(Group *group);
API int32_t streams_join(Group *group);

/* JNI supplies its own thread entry for attach/detach. */
typedef int32_t (*Sink)(void *, const uint8_t *, int32_t);
Group *launch(Emit emit, void *ctx, int producers, int count, void *(*entry)(void *));
void produce(Lane *lane, Sink sink, void *ctx);
void fail_group(Group *group);
#endif
