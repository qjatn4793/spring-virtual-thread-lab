package com.lab.vthreads

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.locks.ReentrantLock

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

    /** S2: DB query 30ms, HikariCP pool=10, no transaction. */
    @GetMapping("/s2/db")
    fun s2Db(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        val balance = scenarioService.pureDbQuery(accountId)
        metrics.inc("s2_success")
        return mapOf("ok" to true, "balance" to balance)
    }

    /** S3 (bad): 150ms external call inside @Transactional. */
    @GetMapping("/s3/tx-http")
    fun s3TxHttp(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        val balance = transactionalService.transactionWithExternalCallInside(accountId)
        metrics.inc("s3_success")
        return mapOf("ok" to true, "balance" to balance)
    }

    /** S3 (fixed): external call moved outside the transaction. */
    @GetMapping("/s3/tx-http-fixed")
    fun s3TxHttpFixed(): Map<String, Any> {
        val accountId = ThreadLocalRandom.current().nextLong(1, 1001)
        scenarioService.simulateExternalHttpCall()
        val balance = transactionalService.shortTransaction(accountId)
        metrics.inc("s3fixed_success")
        return mapOf("ok" to true, "balance" to balance)
    }

    /**
     * S4: synchronized block around a 50ms blocking call.
     * The monitor is created per request so there is no lock contention:
     * the only variable is whether the JVM pins the carrier thread.
     */
    @GetMapping("/s4/sync")
    fun s4Sync(): Map<String, Any> {
        val monitor = Any()
        synchronized(monitor) {
            Thread.sleep(50)
        }
        metrics.inc("s4sync_success")
        return mapOf("ok" to true)
    }

    /** S4 fixed: same per-request lock, but ReentrantLock instead of synchronized. */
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
