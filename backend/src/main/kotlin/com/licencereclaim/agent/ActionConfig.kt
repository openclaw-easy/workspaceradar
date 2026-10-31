package com.licencereclaim.agent

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/** One thread for every tenant's approvals (spec §4.3: one at a time per tenant; the product's scale needs no more). */
@Configuration
class ActionConfig {
    @Bean(BEAN_NAME)
    @ConditionalOnMissingBean(name = [BEAN_NAME])
    fun actionTaskExecutor(): TaskExecutor = ThreadPoolTaskExecutor().apply {
        corePoolSize = 1; maxPoolSize = 1; queueCapacity = 200
        setThreadNamePrefix("action-")
        initialize()
    }
    companion object { const val BEAN_NAME = "actionTaskExecutor" }
}
