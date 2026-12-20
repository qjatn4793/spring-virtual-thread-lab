package com.lab.vthreads

import com.lab.vthreads.db.DbBulkheadRejectedException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice
class GlobalExceptionHandler(private val metrics: LabMetrics) {

    /** Load shed by DbBulkhead: queue full or permit wait exceeded. */
    @ExceptionHandler(DbBulkheadRejectedException::class)
    fun handleBulkhead(
        ex: DbBulkheadRejectedException,
        request: HttpServletRequest,

    ): ResponseEntity<Map<String, Any?>> {
        val scenario = scenarioOf(request.requestURI)
        metrics.inc("${scenario}_bulkhead_${ex.reason.name.lowercase()}")
        return ResponseEntity.status(503)
            .header("Retry-After", "1")
            .body(
                mapOf(
                    "error" to "DB_BULKHEAD_${ex.reason.name}",
                    "scenario" to scenario,
                    "message" to ex.message,
                ),
            )
    }

    @ExceptionHandler(Exception::class)
    fun handle(ex: Exception, request: HttpServletRequest): ResponseEntity<Map<String, Any?>> {

        val chain = generateSequence<Throwable>(ex) { it.cause }.take(20).toList()
        val poolTimeout = chain.any { t ->
            t.javaClass.simpleName.contains("SQLTransientConnectionException") ||
                t.message?.contains("Connection is not available") == true
        }
        val scenario = scenarioOf(request.requestURI)
        val rootMessage = chain.lastOrNull()?.message ?: ex.message
        return if (poolTimeout) {
            // With DbBulkhead in place this should stay at 0. A non-zero value means
            // some code path borrows connections outside the bulkhead.
            metrics.inc("${scenario}_pool_timeout")
            ResponseEntity.status(503).body(
                mapOf(
                    "error" to "POOL_TIMEOUT",
                    "scenario" to scenario,
                    "message" to rootMessage,

                ),
            )
        } else {
            metrics.inc("${scenario}_error")
            ResponseEntity.status(500).body(
                mapOf(
                    "error" to "INTERNAL_ERROR",
                    "scenario" to scenario,
                    "type" to (chain.lastOrNull()?.javaClass?.name ?: ex.javaClass.name),
                    "message" to rootMessage,
                ),
            )
        }
    }

    private fun scenarioOf(uri: String): String = when {

        uri.startsWith("/api/s1") -> "s1"
        uri.startsWith("/api/s2") -> "s2"
        uri.startsWith("/api/s3/tx-http-fixed") -> "s3fixed"
        uri.startsWith("/api/s3") -> "s3"
        uri.startsWith("/api/s4/sync") -> "s4sync"
        uri.startsWith("/api/s4/lock") -> "s4lock"
        else -> "other"
    }
}
