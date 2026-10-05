package com.licencereclaim.digest

import com.licencereclaim.mail.requireEuWest1ForMail
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class DigestConfigTest {

    private fun props(from: String = "changes@app.test", base: String = "https://app.test", key: String = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=") =
        DigestProperties(enabled = true, from = from, appBaseUrl = base, unsubscribeKey = key)

    @Test
    fun `an enabled digest refuses to start with a setting missing`() {
        assertThatCode { props().requireComplete() }.doesNotThrowAnyException()
        assertThatThrownBy { props(from = "").requireComplete() }.hasMessageContaining("digest.from")
        assertThatThrownBy { props(base = "http://app.test").requireComplete() }.hasMessageContaining("https")
        assertThatThrownBy { props(key = " ").requireComplete() }.hasMessageContaining("unsubscribe-key")
        // Caught at startup, not first at send time, where it would fail every email.
        assertThatThrownBy { props(key = "not base64!").requireComplete() }.hasMessageContaining("at least 32 bytes")
        assertThatThrownBy { props(key = "a2V5").requireComplete() }.hasMessageContaining("at least 32 bytes")
    }

    @Test
    fun `an enabled digest refuses to send from outside eu-west-1`() {
        assertThatCode { requireEuWest1ForMail(mapOf("AWS_REGION" to "eu-west-1")) }.doesNotThrowAnyException()
        assertThatThrownBy { requireEuWest1ForMail(mapOf("AWS_REGION" to "us-east-1")) }.hasMessageContaining("eu-west-1")
        assertThatThrownBy { requireEuWest1ForMail(emptyMap()) }.hasMessageContaining("eu-west-1")
    }
}
