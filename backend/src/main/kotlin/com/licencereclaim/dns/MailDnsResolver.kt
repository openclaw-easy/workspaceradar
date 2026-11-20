package com.licencereclaim.dns

/** Spec 2026-11-20 §3.1: the two record types Radar looks up. */
enum class DnsType { MX, TXT }

/**
 * One public DNS answer. Only [None] can ever mean "missing" (ruling 415): it is the authoritative "nothing here", NXDOMAIN or
 * NOERROR with no record of the type ([rcode] says which, for the evidence). [Unknown] is any other outcome (SERVFAIL, REFUSED, a
 * timeout, a network error, an exception, a TXT record over 4 096 characters): nothing may be concluded from it.
 */
sealed interface DnsAnswer {
    /** NOERROR with data: MX as "{preference} {host}", TXT as one string per record, its strings concatenated (RFC 7208 §3.3). */
    data class Records(val rcode: String, val data: List<String>) : DnsAnswer
    data class None(val rcode: String) : DnsAnswer
    data class Unknown(val reason: String) : DnsAnswer
}

/**
 * Spec 2026-11-20 §3.1, ruling 414: how Radar asks public DNS. Production is [DnsJavaResolver] on the system resolver; the e2e
 * harness supplies its own as `@Primary` and refuses to start with the real one (ruling 421). Never throws.
 */
interface MailDnsResolver {
    fun query(name: String, type: DnsType): DnsAnswer
}
