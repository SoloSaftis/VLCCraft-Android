// SPDX-License-Identifier: LGPL-2.1-or-later
#ifndef VLC_DISC_PACING_H
#define VLC_DISC_PACING_H
#include <stdint.h>
#include <stdbool.h>

/* Times in microseconds, rates in bytes per second. Caller holds prefetch lock. */
struct disc_pacing {
    uint32_t normal, maximum, demand;
    uint64_t consumed;
    int64_t sample, next;
};

static inline struct disc_pacing disc_profile(bool dvd, int64_t now)
{
    return (struct disc_pacing) {
        .normal = dvd ? 2000000 : 12000000,
        .maximum = dvd ? 2000000 : 20000000,
        .demand = dvd ? 1000000 : 8000000,
        .sample = now,
    };
}

static inline void disc_consumed(struct disc_pacing *p, uint64_t bytes, int64_t now)
{
    p->consumed += bytes;
    int64_t elapsed = now - p->sample;
    if (elapsed < 250000)
        return;
    uint64_t rate = p->consumed * 1000000 / elapsed;
    if (rate > p->maximum) rate = p->maximum;
    /* Respond quickly to rising demand, smooth brief dips. */
    p->demand = rate > p->demand ? (p->demand + rate) / 2
                                : (7 * p->demand + rate) / 8;
    if (p->demand < 250000) p->demand = 250000;
    p->sample = now;
    p->consumed = 0;
}

static inline uint32_t disc_rate(const struct disc_pacing *p, uint64_t unread)
{
    /* Estimate reserve using bytes actually consumed, excluding seek distance. */
    if (unread >= 3ULL * p->demand) return 0;
    if (unread < p->demand && p->demand >= p->normal * 3 / 4)
        return p->maximum;
    uint32_t refill = p->demand + p->demand / 4;
    if (refill < p->normal) return p->normal;
    return refill < p->maximum ? refill : p->maximum;
}
#endif
