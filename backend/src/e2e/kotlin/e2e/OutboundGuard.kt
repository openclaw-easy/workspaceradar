package e2e

import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.support.HttpRequestWrapper
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.stream.Stream

/** Every attempt to leave localhost. Printed at once, and listed by `GET /__e2e/status`: the harness passes only with none. */
object OutboundGuard {
    val violations = CopyOnWriteArrayList<String>()

    fun refused(how: String, target: String) {
        val line = "${Instant.now()} $how $target"
        violations += line
        System.err.println("[e2e] OUTBOUND REFUSED: $line")
    }
}

/**
 * The one way out of this JVM for names: DNS. Anything that is not this machine is refused, so no SDK (AWS, Stripe,
 * Anthropic) can reach the internet whatever it was configured with. Only a raw IP literal would pass, and nothing in
 * the app dials one. Registered in `META-INF/services`, which is on the harness's classpath and no other.
 */
class LocalhostOnlyResolverProvider : InetAddressResolverProvider() {
    override fun name() = "e2e-localhost-only"

    override fun get(configuration: Configuration): InetAddressResolver {
        val builtin = configuration.builtinResolver()
        val thisHost = configuration.lookupLocalHostName()
        return object : InetAddressResolver {
            override fun lookupByName(host: String, policy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
                if (host.equals("localhost", ignoreCase = true) || host.equals(thisHost, ignoreCase = true)) return builtin.lookupByName(host, policy)
                OutboundGuard.refused("DNS", host)
                throw UnknownHostException("E2E harness: refused to resolve $host")
            }

            override fun lookupByAddress(addr: ByteArray): String = builtin.lookupByAddress(addr)
        }
    }
}

/**
 * The whole of how the app reaches the stub, and the reason `src/main` needs no seam: added to every `RestClient.Builder`
 * through a `RestClientCustomizer`, it re-targets a request the real code built for a real Google host at the local stub, with
 * the path and query byte for byte. The host the code asked for travels in [HOST_HEADER], and the stub refuses a path sent to the
 * wrong one. A request for any other host is refused here, loudly.
 */
class GoogleHostRouter(private val stubBase: String) : ClientHttpRequestInterceptor {
    override fun intercept(request: HttpRequest, body: ByteArray, execution: ClientHttpRequestExecution): ClientHttpResponse {
        val uri = request.uri
        val host = uri.host
        if (uri.scheme != "https" || host !in GOOGLE_HOSTS) {
            OutboundGuard.refused("HTTP", "${request.method} $uri")
            throw IllegalStateException("E2E harness: refused an outbound request to ${uri.scheme}://$host")
        }
        val target = URI.create(stubBase + uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: ""))
        val routed = object : HttpRequestWrapper(request) {
            override fun getURI(): URI = target
        }
        routed.headers.set(HOST_HEADER, host)
        return execution.execute(routed, body)
    }

    companion object {
        const val HOST_HEADER = "X-E2E-Google-Host"
        // www.googleapis.com: the Groups Settings API (groups audit spec §2.3); the stub answers only its `/groups/v1/groups/` route.
        val GOOGLE_HOSTS = setOf("admin.googleapis.com", "licensing.googleapis.com", "oauth2.googleapis.com", "cloudidentity.googleapis.com", "alertcenter.googleapis.com", "www.googleapis.com")
    }
}
