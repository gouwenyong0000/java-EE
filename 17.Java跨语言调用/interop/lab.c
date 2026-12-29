#include "lab.h"
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

API int32_t greet(const char *name, char *out, int32_t capacity) {
    if (!name || !out || capacity < 5) return -1;
    size_t n = strlen(name);
    if (n > (size_t)(capacity - 5)) return -1;
    memcpy(out, "Hi, ", 4);
    memcpy(out + 4, name, n + 1);
    return (int32_t)n + 4;
}

API void reverse_items(int32_t *items, int32_t count) {
    for (int32_t i = 0; i < count / 2; i++) {
        int32_t t = items[i];
        items[i] = items[count - 1 - i];
        items[count - 1 - i] = t;
    }
}

API int32_t point_size(void) { return (int32_t)sizeof(Point); }
API int32_t point_y_offset(void) { return (int32_t)offsetof(Point, y); }

API void swap_sign(Point *point) {
    point->y = -point->y;
    if (point->x != INT32_MIN) point->x = -point->x;
}

struct Box { int32_t value; };

API Box *box_new(int32_t value) {
    Box *box = malloc(sizeof *box);
    if (box) box->value = value;
    return box;
}

API int32_t box_read(const Box *box, int32_t *out) {
    if (!box || !out) return -1;
    *out = box->value;
    return 0;
}

API void box_free(Box *box) { free(box); }

API int64_t visit_three(Visitor visitor, void *context) {
    if (!visitor) return -1;
    int64_t total = 0;
    for (int32_t i = 1; i <= 3; i++) {
        int32_t result = visitor(i, context);
        if (result < 0) return -1;
        total += result;
    }
    return total;
}
