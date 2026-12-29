#ifndef ASYNC_WORKER_H
#define ASYNC_WORKER_H
#include <stdint.h>
#ifdef _WIN32
#define API __declspec(dllexport)
#else
#define API
#endif

typedef struct Job Job;
typedef int32_t (*Listener)(int32_t event, void *context);
enum { DONE = 0, FAILED = 1, STOPPED = 2 };

API Job *subscribe(Listener listener, void *context, int32_t count);
API void request_stop(Job *job);
/* Nonnegative: joined and destroyed. Negative: still owned by caller. */
API int32_t join_unregister(Job *job);
#endif
