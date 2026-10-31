package com.licencereclaim.google.write

import com.licencereclaim.auth.GoogleOAuthService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient

/** The production [GoogleWriterFactory]: the shared RestClient and the tenant's own token source. */
@Configuration
class GoogleWriteConfig {
    @Bean
    fun googleWriterFactory(restClient: RestClient, oauth: GoogleOAuthService): GoogleWriterFactory =
        GoogleWriterFactory { tenantId -> HttpGoogleWorkspaceWriter(restClient, oauth.accessTokenSource(tenantId)) }
}
