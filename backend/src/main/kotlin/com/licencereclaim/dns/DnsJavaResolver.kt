package com.licencereclaim.dns

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.stereotype.Component
import org.xbill.DNS.DClass
import org.xbill.DNS.MXRecord
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Rcode
import org.xbill.DNS.Record
import org.xbill.DNS.Section
import org.xbill.DNS.SimpleResolver
import org.xbill.DNS.TXTRecord
import org.xbill.DNS.Type
import java.net.InetSocketAddress
import java.time.Duration

/**
 * Spec 2026-11-20 §3.1, ruling 414: public DNS through dnsjava, the only file that imports it (`ArchitectureTest`). It asks the
 * system resolver (on Lightsail, AWS's VPC resolver: no new recipient of a customer's domain name), [timeout] per attempt and
 * [attempts] attempts on a timeout or network error; dnsjava retries a truncated answer over TCP itself. NXDOMAIN and NODATA
 * are [DnsAnswer.None]; every other outcome is [DnsAnswer.Unknown]. Never throws.
 *
 * [server]: a resolver to ask instead of the system's, for the tests' loopback stub only. dnsjava's own JVM-wide resolver
 * provider stays off (it returns the JDK's unless `org.dnsjava.spi.enable` is set, which nothing here sets).
 */
@Component
@ConditionalOnMissingBean(MailDnsResolver::class)
class DnsJavaResolver(
    private val server: InetSocketAddress? = null,
    private val timeout: Duration = TIMEOUT,
    private val attempts: Int = ATTEMPTS,
) : MailDnsResolver {

    override fun query(name: String, type: DnsType): DnsAnswer = try {
        val resolver = (server?.let(::SimpleResolver) ?: SimpleResolver()).apply { setTimeout(timeout) }
        val rtype = when (type) { DnsType.MX -> Type.MX; DnsType.TXT -> Type.TXT }
        val query = Message.newQuery(Record.newRecord(Name.fromString(if (name.endsWith(".")) name else "$name."), rtype, DClass.IN))
        var answer: DnsAnswer = DnsAnswer.Unknown("NO_ATTEMPT")
        for (attempt in 1..attempts.coerceAtLeast(1)) {
            val response = try {
                resolver.send(query)
            } catch (e: Exception) {
                answer = DnsAnswer.Unknown(if (timedOut(e)) "TIMEOUT" else "NETWORK_ERROR")
                null
            } ?: continue
            answer = map(response, rtype)
            break
        }
        answer
    } catch (e: Exception) {
        DnsAnswer.Unknown("ERROR")
    }

    private fun timedOut(e: Throwable): Boolean = generateSequence(e) { it.cause }.any {
        it is java.net.SocketTimeoutException || it is java.util.concurrent.TimeoutException || it.message?.contains("timed out", ignoreCase = true) == true
    }

    private fun map(response: Message, rtype: Int): DnsAnswer {
        val rcode = response.rcode
        return when (rcode) {
            Rcode.NXDOMAIN -> DnsAnswer.None("NXDOMAIN")
            Rcode.NOERROR -> {
                // Of the asked type only: a recursive answer may carry the CNAME chain before the records.
                val records = response.getSection(Section.ANSWER).filter { it.type == rtype }
                if (records.isEmpty()) return DnsAnswer.None("NOERROR")
                val data = records.map { r ->
                    when (r) {
                        is MXRecord -> "${r.priority} ${r.target}"
                        is TXTRecord -> r.strings.joinToString("").also { if (it.length > MAX_TXT) return DnsAnswer.Unknown("TXT_TOO_LONG") }
                        else -> r.rdataToString()
                    }
                }
                DnsAnswer.Records("NOERROR", data)
            }
            else -> DnsAnswer.Unknown(Rcode.string(rcode))
        }
    }

    companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(3)
        const val ATTEMPTS = 2
        /** Spec 2026-11-20 §3.1: a TXT record longer than this is no answer. */
        const val MAX_TXT = 4096
    }
}
