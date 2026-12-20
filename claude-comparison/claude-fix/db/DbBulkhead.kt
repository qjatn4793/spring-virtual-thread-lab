package com.lab.vthreads.db

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Admission control in front of every JDBC access.
 *
 * With platform threads, Tomcat's 200-thread pool silently limited how many requests
 * could call getConnection() at once. Virtual threads remove that limit, so all
 * concurrent requests pile up inside HikariCP, where the 1s connection-timeout applies
 * and handoff is not strictly FIFO.
 *
 * This bulkhead puts the queue back in front of the pool, explicitly:

 *  - inFlight  : fair semaphore, permits == pool size -> Hikari never has to make anyone wait
 *  - admission : bounds the total (running + queued); beyond that we shed load immediately
 *  - acquireTimeoutMs : explicit queueing budget instead of Hikari's 1s
 *
 * Waiting on a Semaphore parks a virtual thread (no carrier is held).
 * Rule: one permit == at most one connection. Never call withPermit while already
 * holding a permit, and never do non-DB work (HTTP, sleep) inside the block.
 */
@Component
class DbBulkhead(
    @Value("\${spring.datasource.hikari.maximum-pool-size:10}") private val maxConcurrent: Int,
    @Value("\${lab.db.bulkhead.max-queue:500}") private val maxQueue: Int,
    @Value("\${lab.db.bulkhead.acquire-timeout-ms:3000}") private val acquireTimeoutMs: Long,
) {
    private val inFlight = Semaphore(maxConcurrent, true)
    private val admission = Semaphore(maxConcurrent + maxQueue)


    fun <T> withPermit(block: () -> T): T {
        if (!admission.tryAcquire()) {
            throw DbBulkheadRejectedException(
                DbBulkheadRejectedException.Reason.QUEUE_FULL,
                "DB bulkhead queue full (maxConcurrent=$maxConcurrent, maxQueue=$maxQueue)",
            )
        }
        try {
            val acquired = try {
                inFlight.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DbBulkheadRejectedException(
                    DbBulkheadRejectedException.Reason.INTERRUPTED,
                    "Interrupted while waiting for DB permit",

                )
            }
            if (!acquired) {
                throw DbBulkheadRejectedException(
                    DbBulkheadRejectedException.Reason.TIMEOUT,
                    "No DB permit within ${acquireTimeoutMs}ms",
                )
            }
            try {
                return block()
            } finally {
                inFlight.release()
            }
        } finally {
            admission.release()
        }

    }

    fun snapshot(): Map<String, Any> = mapOf(
        "maxConcurrent" to maxConcurrent,
        "maxQueue" to maxQueue,
        "acquireTimeoutMs" to acquireTimeoutMs,
        "inUse" to (maxConcurrent - inFlight.availablePermits()),
        "waiting" to inFlight.queueLength,
    )
}

class DbBulkheadRejectedException(
    val reason: Reason,
    message: String,
) : RuntimeException(message) {
    enum class Reason { QUEUE_FULL, TIMEOUT, INTERRUPTED }

}
