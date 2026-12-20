package com.lab.vthreads

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.PlatformTransactionManager
import javax.sql.DataSource

@SpringBootApplication
class VirtualThreadsLabApplication

fun main(args: Array<String>) {
    runApplication<VirtualThreadsLabApplication>(*args)
}

@Configuration
class TransactionConfig {
    /**
     * DataSourceTransactionManager pins a JDBC connection to the thread for the whole
     * @Transactional method. That is exactly the behaviour scenario 3 wants to expose.
     */
    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager =
        DataSourceTransactionManager(dataSource)
}
