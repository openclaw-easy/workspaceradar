package com.licencereclaim.config

import org.springframework.context.annotation.Configuration

/**
 * Flyway and JdbcClient are both auto-configured by Spring Boot from
 * spring.datasource.* and spring.flyway.*; this class exists as the documented
 * home for any future datasource tuning rather than to add wiring we do not need.
 */
@Configuration
class DataSourceConfig
