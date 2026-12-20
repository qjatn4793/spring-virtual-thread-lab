package com.lab.vthreads

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service

/**
 * Non-transactional work. Each JdbcTemplate call borrows one HikariCP connection
 * and returns it right after the call (scenario 2).
 */
@Service
class ScenarioService(
    private val jdbcTemplate: JdbcTemplate,
    @Value("\${lab.db-query-delay-ms:30}") private val dbQueryDelayMs: Long,
    @Value("\${lab.external-call-ms:150}") private val externalCallMs: Long,
) {
    fun pureDbQuery(accountId: Long): Long {
        return jdbcTemplate.execute(ConnectionCallback<Long> { conn ->
            conn.createStatement().use { st ->
                st.execute("CALL SLEEP($dbQueryDelayMs)")
            }
            conn.prepareStatement("SELECT balance FROM accounts WHERE id = ?").use { ps ->
                ps.setLong(1, accountId)
                ps.executeQuery().use { rs ->
                    if (rs.next()) rs.getLong(1) else 0L
                }
            }
        }) ?: 0L
    }

    /**
     * External HTTP call is simulated with Thread.sleep. For a virtual thread
     * Thread.sleep unmounts from the carrier (it is the same blocking-I/O shape
     * as a socket read on a virtual-thread-friendly client).
     */
    fun simulateExternalHttpCall() {
        Thread.sleep(externalCallMs)
    }

    fun simulateExternalApiIo(delayMs: Long) {
        Thread.sleep(delayMs)
    }
}
