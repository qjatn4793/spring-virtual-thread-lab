package com.lab.vthreads

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class TransactionalService(
    private val jdbcTemplate: JdbcTemplate,
    @Value("\${lab.external-call-ms:150}") private val externalCallMs: Long,
) {
    /**
     * S3 (bad): external HTTP call (150ms simulated) happens INSIDE @Transactional.
     * The connection is checked out at transaction begin and held until commit.
     */
    @Transactional
    fun transactionWithExternalCallInside(accountId: Long): Long {
        val balance = jdbcTemplate.queryForObject(
            "SELECT balance FROM accounts WHERE id = ?",
            Long::class.java,
            accountId,
        ) ?: 0L

        // External API call while still inside the transaction.
        Thread.sleep(externalCallMs)

        jdbcTemplate.update(
            "INSERT INTO tx_log (account_id, amount, note) VALUES (?, ?, ?)",
            accountId,
            1L,
            "tx-inside",
        )
        return balance
    }

    /**
     * S3 (fixed): only the short DB work runs inside @Transactional.
     */
    @Transactional
    fun shortTransaction(accountId: Long): Long {
        val balance = jdbcTemplate.queryForObject(
            "SELECT balance FROM accounts WHERE id = ?",
            Long::class.java,
            accountId,
        ) ?: 0L
        jdbcTemplate.update(
            "INSERT INTO tx_log (account_id, amount, note) VALUES (?, ?, ?)",
            accountId,
            1L,
            "tx-fixed",
        )
        return balance
    }
}
