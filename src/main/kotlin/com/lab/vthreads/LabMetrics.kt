package com.lab.vthreads

import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

@Component
class LabMetrics {
    private val counters = ConcurrentHashMap<String, LongAdder>()

    fun inc(name: String) {
        counters.computeIfAbsent(name) { LongAdder() }.increment()
    }

    fun snapshot(): Map<String, Long> =
        counters.entries.sortedBy { it.key }.associate { it.key to it.value.sum() }

    fun reset() {
        counters.clear()
    }
}
