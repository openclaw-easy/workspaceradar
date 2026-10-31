package com.licencereclaim.agent

import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter
import com.licencereclaim.google.write.GoogleWriterFactory
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.test.context.TestPropertySource

@TestConfiguration
class FakeWriterConfig {
    @Bean fun fakeWriter() = FakeGoogleWorkspaceWriter()
    @Bean @Primary fun fakeWriterFactory(fake: FakeGoogleWorkspaceWriter): GoogleWriterFactory = GoogleWriterFactory { fake }
    /** Approvals run inline, so a test asserts right after the request returns. */
    @Bean(ActionConfig.BEAN_NAME) @Primary fun syncActionExecutor(): TaskExecutor = SyncTaskExecutor()
}

/** The agent on with actions on, Google writes going to a scripted fake. Its own cached Spring context. */
@TestPropertySource(properties = ["agent.actions-enabled=true"])
@Import(FakeWriterConfig::class)
abstract class ActionsTestBase : AgentTestBase() {
    @Autowired protected lateinit var writer: FakeGoogleWorkspaceWriter
    @Autowired protected lateinit var executor: ActionExecutor

    @BeforeEach fun resetWriter() = writer.reset()
}
