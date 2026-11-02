package com.licencereclaim.google.write

import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.config.RestClientConfig
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient

/**
 * The production [GoogleWriterFactory]: a client of its own and the tenant's own token source.
 *
 * **Not the shared RestClient.** That one resolves to OkHttp (on the classpath through the Anthropic client), which re-sends a
 * request after a connection failure or a 408: a DELETE that landed is sent again, Google answers 404, and the record says
 * FAILED with no undo, for a licence that is gone (Rule 8). The JDK client never re-sends a DELETE, POST or PUT once it has
 * started and does not follow a redirect, so the one retry there is stays [HttpGoogleWorkspaceWriter]'s, for what provably
 * never left. `WriterTransportTest` holds this to account against a real socket. The timeouts are the read client's.
 */
@Configuration
class GoogleWriteConfig {
    @Bean
    fun googleWriterFactory(builder: RestClient.Builder, oauth: GoogleOAuthService): GoogleWriterFactory {
        val client = writerRestClient(builder)
        return GoogleWriterFactory { tenantId -> HttpGoogleWorkspaceWriter(client, oauth.accessTokenSource(tenantId)) }
    }

    companion object {
        /** Not a bean: everything else that asks for a RestClient keeps the shared one. */
        fun writerRestClient(builder: RestClient.Builder): RestClient {
            val settings = ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(RestClientConfig.CONNECT_TIMEOUT)
                .withReadTimeout(RestClientConfig.READ_TIMEOUT)
            return builder.requestFactory(ClientHttpRequestFactories.get(JdkClientHttpRequestFactory::class.java, settings)).build()
        }
    }
}
