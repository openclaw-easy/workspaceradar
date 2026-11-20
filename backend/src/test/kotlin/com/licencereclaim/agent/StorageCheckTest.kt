package com.licencereclaim.agent

import com.licencereclaim.savings.BusinessEdition
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class StorageCheckTest {
    private val starter = BusinessEdition.STARTER.skuId
    private val standard = BusinessEdition.STANDARD.skuId
    private val enterprise = "1010020026"

    /** Three Starter seats: 30 GB each, so 60 GB (61,440 MB) once one goes, and 90% of that is 55,296 MB. */
    private fun check(usedMb: Long?, seats: Map<String, Int> = mapOf(starter to 3), released: String = starter) =
        StorageCheck.afterRelease(DomainStorage(usedMb, seats), released)

    @Test
    fun `tight when the domain uses more than 90 percent of the pool left after one release`() {
        assertThat(check(61_440)).isEqualTo(StorageCheck.Tight(usedGb = 60, poolGb = 60))
        assertThat(check(102_400)).describedAs("already over what would be left").isEqualTo(StorageCheck.Tight(usedGb = 100, poolGb = 60))
    }

    @Test
    fun `exactly at 90 percent is not tight, and one megabyte over is`() {
        assertThat(check(55_296)).isNull()
        assertThat(check(55_297)).isNotNull()
    }

    @Test
    fun `plenty of room is no sentence`() {
        assertThat(check(1_024)).isNull()
        assertThat(check(0)).isNull()
    }

    @Test
    fun `the pool is the edition's own, for the seats that stay`() {
        // Business Standard: 2 TB a user. Two seats leave one, 2,048 GB; 90% of that is 1,887,436.8 MB.
        val two = mapOf(standard to 2)
        assertThat(check(1_887_436, two, standard)).isNull()
        assertThat(check(1_887_437, two, standard)).isEqualTo(StorageCheck.Tight(usedGb = 1843, poolGb = 2048))
    }

    @Test
    fun `the last seat leaves no pool at all`() {
        assertThat(check(1_024, mapOf(starter to 1))).isEqualTo(StorageCheck.Tight(usedGb = 1, poolGb = 0))
        assertThat(check(0, mapOf(starter to 1))).describedAs("nothing stored, nothing to lose").isNull()
    }

    @Test
    fun `two editions mean no claim, however tight either looks`() {
        assertThat(check(10_000_000, mapOf(starter to 3, standard to 1))).isNull()
        assertThat(check(10_000_000, mapOf(starter to 3, standard to 1), standard)).isNull()
    }

    @Test
    fun `an edition we hold no pool figure for means no claim, alone or beside a Business edition`() {
        assertThat(check(10_000_000, mapOf(enterprise to 3), enterprise)).isNull()
        assertThat(check(10_000_000, mapOf(starter to 3, enterprise to 1))).isNull()
    }

    @Test
    fun `no usage figure or no seats means no claim`() {
        assertThat(check(null)).isNull()
        assertThat(check(10_000_000, emptyMap())).isNull()
        assertThat(check(10_000_000, mapOf(starter to 0))).isNull()
        assertThat(StorageCheck.afterRelease(null, starter)).isNull()
    }

    @Test
    fun `a negative figure is Google's oddity, not a measurement`() {
        assertThat(check(-1)).isNull()
    }

    @Test
    fun `releasing a licence that is not the edition says nothing about the pool`() {
        assertThat(check(10_000_000, released = standard)).isNull()
    }

    @Test
    fun `the sentence states both figures and groups the thousands`() {
        assertThat(StorageCheck.sentence(StorageCheck.Tight(usedGb = 2_100, poolGb = 2_048)))
            .isEqualTo("Check storage first: the domain uses about 2,100 GB, and without this licence the pool is about 2,048 GB.")
    }

    @Test
    fun `releases that each look fine can together overrun the pool, and are judged together`() {
        // Ten Starter seats: 300 GB. 200 GB used is fine for one release (270 GB left) and tight for five (150 GB left).
        val ten = DomainStorage(204_800, mapOf(starter to 10))
        assertThat(StorageCheck.afterRelease(ten, starter)).describedAs("alone").isNull()
        assertThat(StorageCheck.afterRelease(ten, starter, releases = 1)).isNull()
        assertThat(StorageCheck.afterRelease(ten, starter, releases = 3)).describedAs("210 GB left, 90% of it is 189 GB").isEqualTo(StorageCheck.Tight(200, 210, 3))
        assertThat(StorageCheck.afterRelease(ten, starter, releases = 5)).isEqualTo(StorageCheck.Tight(200, 150, 5))
        assertThat(StorageCheck.afterRelease(ten, starter, releases = 2)).describedAs("240 GB left, 90% of it is 216 GB").isNull()
    }

    @Test
    fun `the sentence says whose effect it is`() {
        assertThat(StorageCheck.sentence(StorageCheck.Tight(200, 150, 5)))
            .isEqualTo("Check storage first: the domain uses about 200 GB, and if every proposed licence is released the pool is about 150 GB.")
        assertThat(StorageCheck.sentence(StorageCheck.Tight(200, 150, 1)))
            .isEqualTo("Check storage first: the domain uses about 200 GB, and without this licence the pool is about 150 GB.")
    }

    @Test
    fun `when one is already tight and more are proposed, the combined figure is the one stated`() {
        assertThat(check(102_400)).isEqualTo(StorageCheck.Tight(100, 60, 1))
        assertThat(StorageCheck.afterRelease(DomainStorage(102_400, mapOf(starter to 3)), starter, releases = 2)).isEqualTo(StorageCheck.Tight(100, 30, 2))
    }

    @Test
    fun `more releases than seats still leaves a pool of nothing, not a negative one`() {
        assertThat(StorageCheck.afterRelease(DomainStorage(1_024, mapOf(starter to 2)), starter, releases = 5)).isEqualTo(StorageCheck.Tight(1, 0, 5))
    }

    @Test
    fun `the count comes from open keys of that licence alone`() {
        val seat = java.util.UUID.randomUUID()
        val keys = setOf(
            ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat, starter),
            ProposalKey.of(ProposalKind.RELEASE_LICENCE, java.util.UUID.randomUUID(), starter),
            ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat, standard),
            ProposalKey.of(ProposalKind.SUSPEND_USER, seat, null),
            ProposalKey.of(ProposalKind.REASSIGN_LICENCE, seat, starter),
            ProposalKey.of(ProposalKind.REVIEW, null, null, FindingKind.SOLE_SUPER_ADMIN),
        )
        assertThat(StorageCheck.releasesBySku(keys)).isEqualTo(mapOf(starter to 2, standard to 1))
    }

    @Test
    fun `the domain's pool today is the edition's per-user pool times its seats, only when every fact is known`() {
        // Spec 2026-11-20 §6: Home's storage line. Three Starter seats: 90 GB.
        assertThat(StorageCheck.pool(DomainStorage(1_024, mapOf(starter to 3)))).isEqualTo(StorageCheck.Pool(usedMb = 1_024, poolMb = 92_160))
        assertThat(StorageCheck.pool(DomainStorage(0, mapOf(standard to 2)))).isEqualTo(StorageCheck.Pool(usedMb = 0, poolMb = 4L * 1024 * 1024))
        assertThat(StorageCheck.pool(DomainStorage(null, mapOf(starter to 3)))).describedAs("unknown use").isNull()
        assertThat(StorageCheck.pool(DomainStorage(-5, mapOf(starter to 3)))).describedAs("Google's negative oddity").isNull()
        assertThat(StorageCheck.pool(DomainStorage(1_024, mapOf(starter to 3, standard to 1)))).describedAs("two editions").isNull()
        assertThat(StorageCheck.pool(DomainStorage(1_024, mapOf(enterprise to 3)))).describedAs("no pool figure").isNull()
        assertThat(StorageCheck.pool(DomainStorage(1_024, emptyMap()))).describedAs("no seats").isNull()
        assertThat(StorageCheck.pool(null)).isNull()
    }
}
