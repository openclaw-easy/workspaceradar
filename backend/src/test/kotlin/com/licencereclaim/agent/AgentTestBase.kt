package com.licencereclaim.agent

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestPropertySource
import java.util.concurrent.CopyOnWriteArrayList

/** Records every email instead of sending it. [failures] are thrown, one per send, before any is recorded. */
class RecordingMailSender : MailSender {
    val sent = CopyOnWriteArrayList<OutgoingEmail>()
    val failures = CopyOnWriteArrayList<Exception>()

    override fun send(email: OutgoingEmail): String? {
        failures.removeFirstOrNull()?.let { throw it }
        sent += email
        return "ses-${sent.size}"
    }

    fun reset() { sent.clear(); failures.clear() }

    companion object {
        fun throttled() = MailSendFailed("SES Throttling (HTTP 400)")
    }
}

@TestConfiguration
class RecordingMailConfig {
    /** `MailConfig` steps aside for it (`@ConditionalOnMissingBean`), so no SES client is built. */
    @Bean @Primary
    fun recordingMailSender() = RecordingMailSender()
}

/**
 * The agent on, with a recording [MailSender]. Every agent test with Spring shares this one
 * configuration, so they share one cached application context.
 */
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.from=radar@app.test", "agent.app-base-url=https://app.test",
        "agent.link-key=$AGENT_TEST_KEY", "agent.name=Radar", "agent.suspensions-enabled=true",
    ],
)
@Import(RecordingMailConfig::class)
abstract class AgentTestBase : ApiTestBase() {
    @Autowired protected lateinit var mail: RecordingMailSender

    @BeforeEach
    fun resetMail() = mail.reset()
}

const val AGENT_TEST_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
