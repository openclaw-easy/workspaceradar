package com.licencereclaim.dns

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.xbill.DNS.CNAMERecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.MXRecord
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Rcode
import org.xbill.DNS.Record
import org.xbill.DNS.Section
import org.xbill.DNS.TXTRecord
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Spec 2026-11-20 §3.1, ruling 415: dnsjava's answers mapped to [DnsAnswer], against a loopback stub on a random UDP port. Never
 * the network: the resolver is pointed at the stub, never the system's.
 */
class DnsJavaResolverTest {
    private lateinit var socket: DatagramSocket
    private val received = AtomicInteger()
    /** Builds the answer to a query; null leaves it unanswered (a timeout). */
    @Volatile private var answer: (Message) -> Message? = { null }

    @BeforeEach
    fun up() {
        socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val buffer = ByteArray(4096)
            while (!socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (e: Exception) { break }
                received.incrementAndGet()
                val query = Message(packet.data.copyOf(packet.length))
                val reply = answer(query)?.toWire() ?: continue
                socket.send(DatagramPacket(reply, reply.size, packet.socketAddress))
            }
        }
    }

    @AfterEach
    fun down() = socket.close()

    private fun resolver() = DnsJavaResolver(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort), Duration.ofMillis(400), 2)

    private fun reply(query: Message, rcode: Int, vararg records: Record): Message = Message(query.header.id).apply {
        header.setFlag(Flags.QR.toInt())
        header.setFlag(Flags.RA.toInt())
        header.rcode = rcode
        addRecord(query.question, Section.QUESTION)
        records.forEach { addRecord(it, Section.ANSWER) }
    }

    private val name = Name.fromString("x.test.")

    @Test
    fun `NXDOMAIN and NODATA are none, Google's definite nothing`() {
        answer = { q -> reply(q, Rcode.NXDOMAIN) }
        assertThat(resolver().query("x.test", DnsType.MX)).isEqualTo(DnsAnswer.None("NXDOMAIN"))
        answer = { q -> reply(q, Rcode.NOERROR) }
        assertThat(resolver().query("x.test", DnsType.TXT)).isEqualTo(DnsAnswer.None("NOERROR"))
        // Only a CNAME, no record of the type asked: still no data.
        answer = { q -> reply(q, Rcode.NOERROR, CNAMERecord(name, DClass.IN, 300, Name.fromString("y.test."))) }
        assertThat(resolver().query("x.test", DnsType.TXT)).isEqualTo(DnsAnswer.None("NOERROR"))
    }

    @Test
    fun `SERVFAIL, REFUSED and no answer at all are unknown, and a silent server is asked twice`() {
        answer = { q -> reply(q, Rcode.SERVFAIL) }
        assertThat(resolver().query("x.test", DnsType.MX)).isEqualTo(DnsAnswer.Unknown("SERVFAIL"))
        answer = { q -> reply(q, Rcode.REFUSED) }
        assertThat(resolver().query("x.test", DnsType.MX)).isEqualTo(DnsAnswer.Unknown("REFUSED"))

        answer = { null }
        received.set(0)
        val silent = resolver().query("x.test", DnsType.MX)
        assertThat(silent).isInstanceOf(DnsAnswer.Unknown::class.java)
        assertThat(received.get()).isEqualTo(2)
    }

    @Test
    fun `MX records come back as preference and host, TXT strings of one record joined`() {
        answer = { q -> reply(q, Rcode.NOERROR, MXRecord(name, DClass.IN, 300, 10, Name.fromString("smtp.google.com."))) }
        assertThat(resolver().query("x.test", DnsType.MX)).isEqualTo(DnsAnswer.Records("NOERROR", listOf("10 smtp.google.com.")))

        answer = { q ->
            reply(q, Rcode.NOERROR,
                CNAMERecord(name, DClass.IN, 300, Name.fromString("y.test.")),
                TXTRecord(Name.fromString("y.test."), DClass.IN, 300, listOf("v=spf1 include:_spf.google.com", " ~all")),
                TXTRecord(Name.fromString("y.test."), DClass.IN, 300, "google-site-verification=abc"))
        }
        assertThat(resolver().query("x.test.", DnsType.TXT))
            .isEqualTo(DnsAnswer.Records("NOERROR", listOf("v=spf1 include:_spf.google.com ~all", "google-site-verification=abc")))
    }

    @Test
    fun `a name dnsjava cannot even build a query for is unknown, never an exception`() {
        assertThat(resolver().query("a".repeat(300) + ".test", DnsType.MX)).isInstanceOf(DnsAnswer.Unknown::class.java)
    }
}
