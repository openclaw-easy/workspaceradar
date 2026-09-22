package com.licencereclaim.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * The executor [com.licencereclaim.scan.ScanOrchestrator.start] fires a scan onto, so the
 * caller gets the QUEUED job back immediately and can poll rather than block on a run that
 * samples several usage reports. A dedicated small pool rather than Spring Boot's
 * autoconfigured default: a scan is I/O-bound against Google and briefly holds a JDBC
 * connection, so an unbounded or oversized pool here could starve the request-handling
 * threads of connections under load. Named explicitly ([BEAN_NAME]) so the orchestrator can
 * be unambiguous about which executor it wants, rather than relying on there being exactly
 * one [TaskExecutor] bean in the context.
 */
@Configuration
class AsyncConfig {

    @Bean(BEAN_NAME)
    fun scanTaskExecutor(): TaskExecutor = ThreadPoolTaskExecutor().apply {
        corePoolSize = 2
        maxPoolSize = 4
        queueCapacity = 50
        setThreadNamePrefix("scan-")
        initialize()
    }

    companion object {
        const val BEAN_NAME = "scanTaskExecutor"
    }
}
