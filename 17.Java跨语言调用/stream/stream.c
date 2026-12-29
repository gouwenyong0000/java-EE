#include "stream.h"
#include <stdlib.h>
#include <string.h>

void fail_group(Group *g) {
    atomic_store(&g->failed, 1);
    atomic_store(&g->stop, 1);
}

/* Each producer owns its own stack buffer. It is borrowed only during sink(). */
void produce(Lane *lane, Sink sink, void *ctx) {
    Group *g = lane->group;
    uint8_t bytes[WIDTH];
    for (int seq = 0; seq < g->count && !atomic_load(&g->stop); seq++) {
        bytes[0] = (uint8_t)lane->id;
        for (int i = 0; i < 4; i++) bytes[1+i] = (uint8_t)((uint32_t)seq >> (8*i));
        memset(bytes + 5, (seq ^ lane->id) & 255, WIDTH - 5);
        if (sink(ctx, bytes, WIDTH) != 0) {
            fail_group(g);
            break;
        }
    }
}

static int32_t forward(void *ctx, const uint8_t *bytes, int32_t n) {
    Group *g = ctx;
    return g->emit(bytes, n);
}

static void *worker(void *arg) {
    Lane *lane = arg;
    produce(lane, forward, lane->group);
    return NULL;
}

Group *launch(Emit emit, void *ctx, int producers, int count, void *(*entry)(void *)) {
    if (producers < 1 || producers > LIMIT || count < 1) return NULL;
    Group *g = calloc(1, sizeof *g);
    if (!g) return NULL;
    atomic_init(&g->stop, 0);
    atomic_init(&g->failed, 0);
    g->emit = emit;
    g->context = ctx;
    g->count = count;
    for (int i = 0; i < producers; i++) {
        Lane *lane = &g->lanes[i];
        lane->group = g;
        lane->id = i;
        if (pthread_create(&lane->thread, NULL, entry, lane) != 0) {
            fail_group(g);
            break; /* Return a joinable group even on partial startup. */
        }
        g->started++;
    }
    return g;
}

API Group *streams_open(Emit emit, int32_t producers, int32_t count) {
    return emit ? launch(emit, NULL, producers, count, worker) : NULL;
}

API void streams_stop(Group *g) {
    atomic_store(&g->stop, 1);
}

API int32_t streams_join(Group *g) {
    while (g->joined < g->started) {
        if (pthread_join(g->lanes[g->joined].thread, NULL) != 0) return -1;
        g->joined++;
    }
    int failed = atomic_load(&g->failed);
    free(g);
    return failed;
}
