#ifndef LAB_H
#define LAB_H
#include <stdint.h>
#ifdef _WIN32
#define API __declspec(dllexport)
#else
#define API
#endif

typedef struct { int32_t x; double y; } Point;
typedef struct Box Box;
typedef int32_t (*Visitor)(int32_t value, void *context);

API int32_t greet(const char *name, char *out, int32_t capacity);
API void reverse_items(int32_t *items, int32_t count);
API int32_t point_size(void);
API int32_t point_y_offset(void);
API void swap_sign(Point *point);
API Box *box_new(int32_t value);
API int32_t box_read(const Box *box, int32_t *out);
API void box_free(Box *box);
API int64_t visit_three(Visitor visitor, void *context);
#endif
