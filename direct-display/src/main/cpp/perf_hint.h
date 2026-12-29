// Omnihome direct display: Android's performance hints for the desktop's frame threads (MIT).
// See perf_hint.c. All calls on the display's looper thread; a NULL hint does nothing.
#pragma once
#include <stdint.h>

struct perf_hint;

struct perf_hint *perf_hint_create(void); // NULL without the API (before Android 13)
void perf_hint_destroy(struct perf_hint *h);
// Finds the desktop's frame threads again (at most every 3 s unless forced) and updates the session.
void perf_hint_threads(struct perf_hint *h, int64_t now_ns, int force);
void perf_hint_target(struct perf_hint *h, int64_t period_ns);
void perf_hint_frame(struct perf_hint *h, int64_t start_ns, int64_t duration_ns);
void perf_hint_boost(struct perf_hint *h, int64_t now_ns);
