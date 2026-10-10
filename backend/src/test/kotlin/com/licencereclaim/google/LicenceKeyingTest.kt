package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class LicenceKeyingTest {

    private fun user(id: String, email: String) =
        GoogleUser(id, email, suspended = false, archived = false, orgUnitPath = "/", creationTime = Instant.EPOCH, lastLoginTime = null)

    private fun licence(userId: String) = LicenceAssignment(userId, "Google-Apps", "1010020027", "Business Standard")

    private val users = listOf(user("1001", "alice@example.test"), user("1002", "bob@example.test"))

    @Test
    fun `an email in any case is re-keyed to the Directory id`() {
        val keyed = listOf(licence("Alice@EXAMPLE.test"), licence("bob@example.test")).keyedByDirectoryId(users)
        assertThat(keyed.map { it.userId }).containsExactly("1001", "1002")
    }

    @Test
    fun `an assignment already carrying the Directory id is kept`() {
        assertThat(listOf(licence("1002")).keyedByDirectoryId(users).single().userId).isEqualTo("1002")
    }

    @Test
    fun `a holder absent from the roster is left unchanged`() {
        assertThat(listOf(licence("gone@example.test")).keyedByDirectoryId(users).single().userId)
            .isEqualTo("gone@example.test")
    }

    /** 2026-10-10 audit: Licensing lags Directory; the unmatched are separated, not fatal. */
    @Test
    fun `matching separates the licences that name no Directory user, as Licensing sent them`() {
        val match = listOf(licence("Alice@example.test"), licence("gone@example.test"), licence("1002")).matchedToDirectory(users)
        assertThat(match.matched.map { it.userId }).containsExactly("1001", "1002")
        assertThat(match.unmatched).containsExactly(licence("gone@example.test"))
    }

    @Test
    fun `everything but the key is preserved`() {
        val keyed = listOf(licence("alice@example.test")).keyedByDirectoryId(users).single()
        assertThat(keyed).isEqualTo(licence("1001"))
    }
}
