package com.lab.vthreads

import com.lab.vthreads.db.DbBulkhead
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service

/**
 * Non-transactional work. Each JdbcTemplate call borrows one HikariCP connection
 * and returns it right after the call (scenario 2).
 *
 * S2 fix: the DB call runs inside DbBulkhead, so at most `pool size` requests touch
 * HikariCP at once and everyone else waits in a fair, explicitly bounded queue.
 */
@Service

class ScenarioService(
    private val jdbcTemplate: JdbcTemplate,
    private val dbBulkhead: DbBulkhead,
    @Value("\${lab.db-query-delay-ms:30}") private val dbQueryDelayMs: Long,
    @Value("\${lab.external-call-ms:150}") private val externalCallMs: Long,
) {
    fun pureDbQuery(accountId: Long): Long = dbBulkhead.withPermit {
        jdbcTemplate.execute(ConnectionCallback<Long> { conn ->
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
     * Thread.sleep unmounts from the carrier (same shape as a socket read on a
     * virtual-thread-friendly client). Must never be called while holding a DB
     * permit, a connection, or a monitor.
     */
    fun simulateExternalHttpCall() {
        Thread.sleep(externalCallMs)
    }

    fun simulateExternalApiIo(delayMs: Long) {
        Thread.sleep(delayMs)

    }
}
