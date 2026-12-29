#include <stdint.h>
#ifdef _WIN32
#define API __declspec(dllexport)
#else
#define API
#endif

API int64_t add(int32_t a, int32_t b) {
    return (int64_t)a + b;
}

API int64_t sum_array(const int32_t *items, int32_t size) {
    int64_t total = 0;
    for (int32_t i = 0; i < size; i++) {
        total += items[i];
    }
    return total;
}
