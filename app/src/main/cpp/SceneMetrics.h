#pragma once

#include <chrono>
#include <cstdint>

namespace ledger {

// The render looper owns the probe for one tick, including any synchronous layout
// callbacks. No page strings, event keys or drawing contents are retained.
struct SceneMetrics {
    using Clock = std::chrono::steady_clock;
    static inline thread_local SceneMetrics *current = nullptr;
    int64_t layoutUs = 0, planUs = 0, bindUs = 0, mountUs = 0, unmountUs = 0;
    int layouts = 0, measured = 0, reused = 0, mounts = 0, unmounts = 0;
    int cachedGroups = 0, backdrop = -1;

    static auto elapsed(Clock::time_point start) {
        return std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start).count();
    }

    struct Scope {
        SceneMetrics *previous;
        explicit Scope(SceneMetrics *metrics) : previous(current) { current = metrics; }
        ~Scope() { current = previous; }
    };

    struct Timer {
        int64_t SceneMetrics::*field;
        Clock::time_point start;
        explicit Timer(int64_t SceneMetrics::*value) : field(value) {
            if (current)
                start = Clock::now();
        }
        ~Timer() {
            if (current)
                current->*field += elapsed(start);
        }
    };
};

} // namespace ledger
