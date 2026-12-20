package com.lab.vthreads

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@RestController
@RequestMapping("/api")
class ScenarioController(
    private val scenarioService: ScenarioService,
    private val transactionalService: TransactionalService,
    private val metrics: LabMetrics,

) {
    /** S1: pure blocking I/O (external API 100ms), no DB. */
    @GetMapping("/s1/io")
    fun s1Io(@RequestParam(defaultValue = "100") delayMs: Long?): Map<String, Any> {
        scenarioService.simulateExternalApiIo(delayMs ?: 100L)
        metrics.inc("s1_success")
        return mapOf("ok" to true)
    }

    /** S2: DB query 30ms, HikariCP pool=10, no transaction. Now behind DbBulkhead. */
    @GetMapping("/s2/db")
    fun s2Db(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        val balance = scenarioService.pureDbQuery(accountId)
        metrics.inc("s2_success")
        return mapOf("ok" to true, "balance" to balance)

    }

    /** S3: read -> 150ms external call (no connection held) -> short write transaction. */
    @GetMapping("/s3/tx-http")
    fun s3TxHttp(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        val balance = transactionalService.readThenExternalCallThenWrite(accountId)
        metrics.inc("s3_success")
        return mapOf("ok" to true, "balance" to balance)
    }

    /** S3 (fixed variant): external call first, then a short transaction. */
    @GetMapping("/s3/tx-http-fixed")
    fun s3TxHttpFixed(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        scenarioService.simulateExternalHttpCall()

        val balance = transactionalService.shortTransaction(accountId)
        metrics.inc("s3fixed_success")
        return mapOf("ok" to true, "balance" to balance)
    }

    /**
     * S4: same experiment shape (per-request lock, no contention), but ReentrantLock
     * instead of synchronized. On JDK 21 a virtual thread blocked while holding a
     * monitor pins its carrier; while holding a j.u.c lock it unmounts normally.
     *
     * If this lock ever has to guard shared state, make it a shared field, but then do
     * not hold it across blocking I/O: 300 x 50ms under one lock is 15s serialized on
     * any thread model.
     */
    @GetMapping("/s4/sync")
    fun s4Sync(): Map<String, Any> {

        val lock = ReentrantLock()
        lock.withLock {
            Thread.sleep(50)
        }
        metrics.inc("s4sync_success")
        return mapOf("ok" to true)
    }

    /** S4 reference: identical to /s4/sync now, kept for A/B comparison. */
    @GetMapping("/s4/lock")
    fun s4Lock(): Map<String, Any> {
        val lock = ReentrantLock()
        lock.lock()
        try {
            Thread.sleep(50)
        } finally {

            lock.unlock()
        }
        metrics.inc("s4lock_success")
        return mapOf("ok" to true)
    }
}
