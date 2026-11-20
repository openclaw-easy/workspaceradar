package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FixtureDomain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The reads Ask Radar adds, each a plain read of stored rows (spec §3). */
class AskReadsTest : ApiTestBase() {

    @Test
    fun `a licence's first sighting is the start of the oldest scan that saw it`() {
        val (t, first) = runFixtureScan("ask-first-seen")
        val firstStarted = jobs.find(t, first)!!.startedAt!!
        val second = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seen = results.licenceFirstSeen(t, second.id)
        assertThat(seen).isNotEmpty()
        assertThat(seen.values.toSet()).describedAs("every pair the second scan holds was first seen by the first").containsOnly(firstStarted)
        assertThat(seen.keys.map { it.first }.toSet()).isEqualTo(results.seatLicenceSkus(t, second.id).keys)
    }

    @Test
    fun `the previous finished scan is the newest finished one that started before`() {
        val (t, first) = runFixtureScan("ask-previous")
        val second = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(jobs.previousFinished(t, second)!!.id).isEqualTo(first)
        assertThat(jobs.previousFinished(t, jobs.find(t, first)!!)).isNull()
    }

    @Test
    fun `creation times are read for the seats asked, and only the tenant's`() {
        val (t, _) = runFixtureScan("ask-created")
        val seat = anySeatId(t)
        val other = tenants.create("C-ask-created-other", "ask-created-other.test").id
        assertThat(seats.creationTimes(t, setOf(seat))).containsOnlyKeys(seat)
        assertThat(seats.creationTimes(other, setOf(seat))).isEmpty()
        assertThat(seats.creationTimes(t, emptySet())).isEmpty()
    }
}
