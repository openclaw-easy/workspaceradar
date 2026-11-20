package com.licencereclaim.api

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.signedIn
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.util.UUID

/** Spec 2026-11-20 §3: one endpoint, the tenant from the session, only the newest finished scan. */
class AskApiTest : AgentTestBase() {
    private fun ask(t: UUID?, path: String) = mockMvc.get(path) { if (t != null) signedIn(t) }

    @Test
    fun `asking needs a session`() {
        val (_, j) = runFixtureScan("ask-401")
        ask(null, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=$j").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `an unknown question is 404, never a 400`() {
        val (t, j) = runFixtureScan("ask-404q")
        ask(t, "/api/v1/agent/ask/NOT_A_QUESTION?jobId=$j").andExpect { status { isNotFound() } }
        ask(t, "/api/v1/agent/ask/savings_when?jobId=$j").andExpect { status { isNotFound() } }
    }

    @Test
    fun `a job id is required, and a malformed one is no scan (ruling 296)`() {
        val (t, _) = runFixtureScan("ask-jobid")
        ask(t, "/api/v1/agent/ask/SAVINGS_WHEN").andExpect { status { isBadRequest() }; jsonPath("$.error") { value("JOB_ID_REQUIRED") } }
        ask(t, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=not-a-uuid").andExpect { status { isNotFound() } }
    }

    @Test
    fun `another tenant's scan and an unfinished scan are 404`() {
        val (a, _) = runFixtureScan("ask-tenant-a")
        val (_, other) = runFixtureScan("ask-tenant-b")
        ask(a, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=$other").andExpect { status { isNotFound() } }
        // In flight and never picked up: ROSTER_READY is past the queue the scan runner sweeps.
        val running = jobs.create(a, FixtureDomain.THRESHOLD_DAYS)
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where id = ?").param(running.id).update()
        ask(a, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=${running.id}").andExpect { status { isNotFound() } }
    }

    @Test
    fun `an older finished scan is 409 with the newest job id`() {
        val (t, first) = runFixtureScan("ask-409")
        val second = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        ask(t, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=$first").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_LATEST_SCAN") }
            jsonPath("$.latestJobId") { value(second.id.toString()) }
        }
        ask(t, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=${second.id}").andExpect { status { isOk() } }
    }

    @Test
    fun `an answer carries its question, its scan and every word the card shows`() {
        val (t, j) = runFixtureScan("ask-dto")
        ask(t, "/api/v1/agent/ask/SAVINGS_WHEN?jobId=$j").andExpect {
            status { isOk() }
            jsonPath("$.question") { value("SAVINGS_WHEN") }
            jsonPath("$.questionText") { value("What can I save, and when?") }
            jsonPath("$.jobId") { value(j.toString()) }
            jsonPath("$.footer") { value(startsWith("From the scan of ")) }
            jsonPath("$.figures[0].line") { value(containsString(" · counted · ")) }
            jsonPath("$.related[0].id") { value("SUSPENDED_LICENSED") }
            jsonPath("$.related[0].text") { value("Which suspended accounts still hold a licence?") }
        }
    }

    @Test
    fun `Home carries the 15 questions with their words, none locked while billing is off`() {
        val (t, j) = runFixtureScan("ask-home")
        mockMvc.get("/api/v1/agent/home?jobId=$j") { signedIn(t) }.andExpect {
            status { isOk() }
            jsonPath("$.ask.length()") { value(15) }
            jsonPath("$.ask[0].id") { value("SAVINGS_WHEN") }
            jsonPath("$.ask[0].text") { value("What can I save, and when?") }
            jsonPath("$.ask[0].groupHeading") { value("Licences and money") }
            jsonPath("$.ask[0].starred") { value(true) }
            jsonPath("$.ask[4].id") { value("GEMINI_NO_ACTIVITY") }
            jsonPath("$.ask[4].locked") { value(false) }
        }
    }
}
