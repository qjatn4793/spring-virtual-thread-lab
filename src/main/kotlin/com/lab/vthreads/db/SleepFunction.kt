package com.lab.vthreads.db

/**
 * H2 alias target. CALL SLEEP(30) makes the database call take 30ms while the
 * JDBC connection stays checked out of HikariCP, which mimics a real slow query.
 */
object SleepFunction {
    @JvmStatic
    fun sleep(ms: Long) {
        Thread.sleep(ms)
    }
}
