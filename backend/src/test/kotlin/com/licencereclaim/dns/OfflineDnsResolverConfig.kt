package com.licencereclaim.dns

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap

/**
 * The test suite never asks real DNS: every scan a test runs would otherwise send its tenant's domain to the machine's resolver
 * (dnsjava speaks UDP to it directly) and wait out the timeouts. Every answer is unknown, so no test scan claims a mail-DNS gap,
 * unless a test registers answers for a domain of its own in [answersFor] (and removes them after): a name at or under that
 * domain is then answered by them. Picked up by component scanning, as [com.licencereclaim.StoredSessionMockMvc] is; tests of the
 * stage build their own resolver.
 */
@Configuration(proxyBeanMethods = false)
class OfflineDnsResolverConfig {
    @Bean
    @Primary
    fun offlineMailDnsResolver(): MailDnsResolver = object : MailDnsResolver {
        override fun query(name: String, type: DnsType): DnsAnswer {
            val n = name.trimEnd('.').lowercase()
            val answers = answersFor.entries.firstOrNull { (domain, _) -> n == domain || n.endsWith(".$domain") }?.value
            return answers?.invoke(n, type) ?: DnsAnswer.Unknown(REASON)
        }
    }

    companion object {
        const val REASON = "OFFLINE_IN_TESTS"

        /** Per test domain (lower case, no trailing dot): the answers a test's scans get. Unique domains keep tests apart. */
        val answersFor = ConcurrentHashMap<String, (String, DnsType) -> DnsAnswer>()
    }
}
