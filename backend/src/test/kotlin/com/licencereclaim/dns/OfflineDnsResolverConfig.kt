package com.licencereclaim.dns

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary

/**
 * The test suite never asks real DNS: every scan a test runs would otherwise send its tenant's domain to the machine's resolver
 * (dnsjava speaks UDP to it directly) and wait out the timeouts. Every answer is unknown, so no test scan claims a mail-DNS gap.
 * Picked up by component scanning, as [com.licencereclaim.StoredSessionMockMvc] is; tests of the stage build their own resolver.
 */
@Configuration(proxyBeanMethods = false)
class OfflineDnsResolverConfig {
    @Bean
    @Primary
    fun offlineMailDnsResolver(): MailDnsResolver = object : MailDnsResolver {
        override fun query(name: String, type: DnsType): DnsAnswer = DnsAnswer.Unknown(REASON)
    }

    companion object {
        const val REASON = "OFFLINE_IN_TESTS"
    }
}
