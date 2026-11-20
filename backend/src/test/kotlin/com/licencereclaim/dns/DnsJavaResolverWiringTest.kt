package com.licencereclaim.dns

import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.MailDnsRepository
import com.licencereclaim.scan.MailDnsStage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.FilterType

/**
 * Ruling 488: with no other resolver (production has none), component scanning of the real `dns` package makes [DnsJavaResolver]
 * the one [MailDnsResolver], and [MailDnsStage] holds it; with one already registered (the e2e harness's), none is made. Every
 * other test context has [OfflineDnsResolverConfig]'s resolver instead, so nothing else shows the production wiring.
 */
class DnsJavaResolverWiringTest {
    @Configuration(proxyBeanMethods = false)
    @ComponentScan(
        basePackageClasses = [DnsJavaResolver::class],
        excludeFilters = [ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = [OfflineDnsResolverConfig::class, DnsJavaResolverWiringTest::class])],
    )
    class ProductionDns

    @Test
    fun `the production wiring makes DnsJavaResolver the mail DNS resolver, and the stage holds it`() {
        ApplicationContextRunner()
            .withUserConfiguration(ProductionDns::class.java, MailDnsStage::class.java)
            .withBean(MailDnsRepository::class.java, { mock<MailDnsRepository>() })
            .withBean(EvidenceRepository::class.java, { mock<EvidenceRepository>() })
            .run { ctx ->
                assertThat(ctx).hasNotFailed().hasSingleBean(MailDnsResolver::class.java)
                val resolver = ctx.getBean(MailDnsResolver::class.java)
                assertThat(resolver).isInstanceOf(DnsJavaResolver::class.java)
                val held = MailDnsStage::class.java.getDeclaredField("resolver").apply { isAccessible = true }.get(ctx.getBean(MailDnsStage::class.java))
                assertThat(held).isSameAs(resolver)
            }
    }

    @Test
    fun `a resolver registered before the context starts is the only one, as in the e2e harness`() {
        val fixture = object : MailDnsResolver {
            override fun query(name: String, type: DnsType): DnsAnswer = DnsAnswer.Unknown("FIXTURE")
        }
        ApplicationContextRunner()
            .withInitializer { it.beanFactory.registerSingleton("fixtureDnsResolver", fixture) }
            .withUserConfiguration(ProductionDns::class.java, MailDnsStage::class.java)
            .withBean(MailDnsRepository::class.java, { mock<MailDnsRepository>() })
            .withBean(EvidenceRepository::class.java, { mock<EvidenceRepository>() })
            .run { ctx ->
                assertThat(ctx).hasNotFailed().hasSingleBean(MailDnsResolver::class.java).doesNotHaveBean(DnsJavaResolver::class.java)
                assertThat(ctx.getBean(MailDnsResolver::class.java)).isSameAs(fixture)
            }
    }
}
