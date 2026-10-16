package com.licencereclaim.config

import org.springframework.context.annotation.Configuration
import org.springframework.http.CacheControl
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.util.concurrent.TimeUnit

/**
 * Vite names every bundle by its content hash, and the self-hosted fonts never change under a
 * name, so a browser may keep both for a year. Until 2026-10-16 they shipped with only
 * `Last-Modified` (the deploy time), which cost a return visitor about ten revalidation
 * round-trips before the app painted (audit 2026-10-16, C6).
 *
 * Only these two prefixes. No default max-age is set for the rest of `static/`: the resource
 * handler would write that header after [SecurityHeadersFilter] set `no-cache` on `/` and
 * `/index.html`, and those two must keep revalidating (two policies share one URL).
 */
@Configuration
class StaticAssetCaching : WebMvcConfigurer {

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        val year = CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable()
        registry.addResourceHandler("/assets/**").addResourceLocations("classpath:/static/assets/").setCacheControl(year)
        registry.addResourceHandler("/fonts/**").addResourceLocations("classpath:/static/fonts/").setCacheControl(year)
    }
}
