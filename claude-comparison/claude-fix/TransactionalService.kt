package com.lab.vthreads

import com.lab.vthreads.db.DbBulkhead
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Programmatic transactions (TransactionTemplate) instead of @Transactional:
 * the @Transactional proxy grabs the connection before the method body runs, so a
 * bulkhead inside the body would be too late. Here the order is always
 * permit -> connection -> short DB work -> release.
 */
@Service
class TransactionalService(

    private val jdbcTemplate: JdbcTemplate,
    private val scenarioService: ScenarioService,
    private val dbBulkhead: DbBulkhead,
    transactionManager: PlatformTransactionManager,
) {
    private val txTemplate = TransactionTemplate(transactionManager)

    /**
     * S3 fix for /api/s3/tx-http. Keeps the original order (read -> external call -> write)
     * but no connection or permit is held during the 150ms external call.
     *
     *  1) read   : auto-commit query, connection returned immediately (~1ms)
     *  2) external call : holds nothing
     *  3) write  : short transaction (~1ms)
     *
     * Note: the original version did not protect the read either (a plain SELECT takes

     * no lock under READ COMMITTED). If the write depends on the read value, use a
     * conditional UPDATE / version column instead of a long transaction.
     */
    fun readThenExternalCallThenWrite(accountId: Long): Long {
        val balance = dbBulkhead.withPermit { selectBalance(accountId) }

        scenarioService.simulateExternalHttpCall()

        dbBulkhead.withPermit {
            txTemplate.executeWithoutResult {
                insertLog(accountId, "tx-split")
            }
        }
        return balance
    }


    /**
     * S3 (fixed variant, /api/s3/tx-http-fixed): only the short DB work runs inside a transaction.
     */
    fun shortTransaction(accountId: Long): Long = dbBulkhead.withPermit {
        txTemplate.execute<Long> {
            val balance = selectBalance(accountId)
            insertLog(accountId, "tx-fixed")
            balance
        } ?: 0L
    }

    private fun selectBalance(accountId: Long): Long =
        jdbcTemplate.queryForObject(
            "SELECT balance FROM accounts WHERE id = ?",
            Long::class.java,
            accountId,

        ) ?: 0L

    private fun insertLog(accountId: Long, note: String) {
        jdbcTemplate.update(
            "INSERT INTO tx_log (account_id, amount, note) VALUES (?, ?, ?)",
            accountId,
            1L,
            note,
        )
    }
}
