package com.lab.vthreads

import com.lab.vthreads.db.DbBulkhead
import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import javax.sql.DataSource

@RestController
@RequestMapping("/api")
class StatsController(
    private val dataSource: DataSource,
    private val metrics: LabMetrics,

    private val dbBulkhead: DbBulkhead,
    @Value("\${spring.threads.virtual.enabled:false}") private val virtualEnabled: Boolean,
) {
    private val hikari: HikariDataSource? by lazy {
        (dataSource as? HikariDataSource) ?: dataSource.unwrap(HikariDataSource::class.java)
    }

    @GetMapping("/stats")
    fun stats(): Map<String, Any?> {
        val mx = hikari?.hikariPoolMXBean
        return mapOf(
            "virtualEnabled" to virtualEnabled,
            "hikari" to mapOf(
                "poolName" to hikari?.poolName,
                "active" to mx?.activeConnections,
                "idle" to mx?.idleConnections,

                "total" to mx?.totalConnections,
                "pending" to mx?.threadsAwaitingConnection,   // should stay ~0 behind the bulkhead
                "maximumPoolSize" to hikari?.maximumPoolSize,
                "connectionTimeoutMs" to hikari?.connectionTimeout,
            ),
            "dbBulkhead" to dbBulkhead.snapshot(),           // the queue now lives here
            "counters" to metrics.snapshot(),
            "timestamp" to System.currentTimeMillis(),
        )
    }

    @PostMapping("/stats/reset")
    fun reset(): Map<String, Any> {
        metrics.reset()
        return mapOf("ok" to true)
    }

}
