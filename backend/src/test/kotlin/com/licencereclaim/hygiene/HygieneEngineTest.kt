package com.licencereclaim.hygiene

import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.hygiene.HygieneEngine.Companion.ADMIN_ROLES
import com.licencereclaim.hygiene.HygieneEngine.Companion.AUTHORIZED_APPS
import com.licencereclaim.hygiene.HygieneEngine.Companion.LESS_SECURE_APPS
import com.licencereclaim.hygiene.HygieneEngine.Companion.PASSWORD_LENGTH_COMPLIANCE
import com.licencereclaim.hygiene.HygieneEngine.Companion.PASSWORD_STRENGTH
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_ENFORCED
import com.licencereclaim.hygiene.HygieneEngine.Companion.TWO_SV_ENROLLED
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class HygieneEngineTest {

    private val engine = HygieneEngine()
    private val tenant = UUID.randomUUID()
    private fun seatIdFor(t: UUID, googleId: String) = UUID.nameUUIDFromBytes("$t:$googleId".toByteArray())
    private fun seat(googleId: String) = seatIdFor(tenant, googleId)

    private fun judge(rows: List<UsageReportRow>, seats: List<String>) =
        engine.judge(tenant, ::seatIdFor, seats.map(::seat), UsageReport(LocalDate.of(2026, 9, 16), rows))

    private val fullRow = mapOf(
        TWO_SV_ENROLLED to "true",
        TWO_SV_ENFORCED to "false",
        ADMIN_ROLES to "2",
        AUTHORIZED_APPS to "5",
        PASSWORD_STRENGTH to "STRONG",
        PASSWORD_LENGTH_COMPLIANCE to "COMPLIANT",
        LESS_SECURE_APPS to "false",
    )

    @Test
    fun `every reported fact is read as a typed value`() {
        val s = judge(listOf(UsageReportRow("a", fullRow)), listOf("a")).single()
        assertThat(s.inReport).isTrue()
        assertThat(s.twoSvEnrolled).isTrue()
        assertThat(s.twoSvEnforced).isFalse()
        assertThat(s.adminRoles).isEqualTo(2)
        assertThat(s.authorizedApps).isEqualTo(5)
        assertThat(s.passwordStrength).isEqualTo(PasswordStrength.STRONG)
        assertThat(s.passwordLengthCompliant).isTrue()
        assertThat(s.lessSecureAppsAllowed).isFalse()
    }

    @Test
    fun `a seat missing from the report is unknown on every fact, never compliant`() {
        val s = judge(emptyList(), listOf("a")).single()
        assertThat(s.inReport).isFalse()
        assertThat(listOf(s.twoSvEnrolled, s.twoSvEnforced, s.adminRoles, s.authorizedApps, s.passwordStrength, s.passwordLengthCompliant, s.lessSecureAppsAllowed))
            .containsOnlyNulls()
    }

    @Test
    fun `a missing or unrecognised value is unknown, and the raw password labels are kept`() {
        val s = judge(
            listOf(
                UsageReportRow(
                    "a",
                    mapOf(
                        TWO_SV_ENROLLED to "yes",
                        ADMIN_ROLES to "-1",
                        AUTHORIZED_APPS to "many",
                        PASSWORD_STRENGTH to "MEDIUM",
                        PASSWORD_LENGTH_COMPLIANCE to "SOMETIMES",
                        LESS_SECURE_APPS to null,
                    ),
                ),
            ),
            listOf("a"),
        ).single()
        assertThat(s.twoSvEnrolled).isNull()
        assertThat(s.twoSvEnforced).isNull()
        assertThat(s.adminRoles).isNull()
        assertThat(s.authorizedApps).isNull()
        assertThat(s.passwordStrength).isNull()
        assertThat(s.passwordStrengthRaw).isEqualTo("MEDIUM")
        assertThat(s.passwordLengthCompliant).isNull()
        assertThat(s.passwordLengthComplianceRaw).isEqualTo("SOMETIMES")
        assertThat(s.lessSecureAppsAllowed).isNull()
    }

    @Test
    fun `values are read regardless of case and padding`() {
        val s = judge(
            listOf(UsageReportRow("a", mapOf(TWO_SV_ENROLLED to " TRUE ", PASSWORD_STRENGTH to "weak", PASSWORD_LENGTH_COMPLIANCE to "non_compliant"))),
            listOf("a"),
        ).single()
        assertThat(s.twoSvEnrolled).isTrue()
        assertThat(s.passwordStrength).isEqualTo(PasswordStrength.WEAK)
        assertThat(s.passwordLengthCompliant).isFalse()
    }

    @Test
    fun `the summary counts yes, no and unknown separately, and admins without 2SV`() {
        val seats = judge(
            listOf(
                UsageReportRow("admin-ok", fullRow),
                UsageReportRow("admin-no2sv", fullRow + (TWO_SV_ENROLLED to "false")),
                // Not an admin, and without 2SV: must not be counted among admins without 2SV.
                UsageReportRow("user", fullRow + (ADMIN_ROLES to "0") + (AUTHORIZED_APPS to "0") + (PASSWORD_STRENGTH to "WEAK") + (TWO_SV_ENROLLED to "false")),
                UsageReportRow("roles-unknown", fullRow - ADMIN_ROLES),
            ),
            listOf("admin-ok", "admin-no2sv", "user", "roles-unknown", "absent"),
        )
        val sum = engine.summarise(seats)
        assertThat(sum.seatCount).isEqualTo(5)
        assertThat(sum.twoSvEnrolled).isEqualTo(Tally(yes = 2, no = 2, unknown = 1))
        assertThat(sum.admins).isEqualTo(Tally(yes = 2, no = 1, unknown = 2))
        assertThat(sum.adminsTwoSvEnrolled).isEqualTo(Tally(yes = 1, no = 1, unknown = 0))
        assertThat(sum.strongPassword).isEqualTo(Tally(yes = 3, no = 1, unknown = 1))
        assertThat(sum.seatsWithAuthorizedApps).isEqualTo(Tally(yes = 3, no = 1, unknown = 1))
        assertThat(sum.totalAuthorizedApps).isEqualTo(15)
        assertThat(sum.lessSecureAppsAllowed).isEqualTo(Tally(yes = 0, no = 4, unknown = 1))
    }

    // ---- Super admins, from the Directory alone ----

    @Test
    fun `the Directory's flag and sign-in are kept, the sign-in only for a super admin, and unknown stays unknown`() {
        val signedIn = java.time.Instant.parse("2026-01-01T00:00:00Z")
        val seats = listOf("super", "plain", "silent", "neverSignedIn", "notInReport")
        val bySeat = engine.judge(
            tenant, ::seatIdFor, seats.map(::seat), UsageReport(LocalDate.of(2026, 9, 16), seats.dropLast(1).map { UsageReportRow(it, fullRow) }),
            directorySuperAdmin = mapOf("super" to true, "plain" to false, "neverSignedIn" to true, "notInReport" to true).mapKeys { seat(it.key) },
            directoryLastSignIn = mapOf("super" to signedIn, "plain" to signedIn, "silent" to signedIn, "notInReport" to signedIn).mapKeys { seat(it.key) },
        ).associateBy { it.seatId }

        assertThat(bySeat.getValue(seat("super")).superAdmin).isTrue()
        assertThat(bySeat.getValue(seat("super")).lastSignInAt).isEqualTo(signedIn)
        assertThat(bySeat.getValue(seat("plain")).superAdmin).isFalse()
        assertThat(bySeat.getValue(seat("plain")).lastSignInAt).describedAs("nobody else's sign-in is kept").isNull()
        assertThat(bySeat.getValue(seat("silent")).superAdmin).isNull()
        assertThat(bySeat.getValue(seat("silent")).lastSignInAt).isNull()
        assertThat(bySeat.getValue(seat("neverSignedIn")).lastSignInAt).isNull()
        assertThat(bySeat.getValue(seat("notInReport")).inReport).isFalse()
        assertThat(bySeat.getValue(seat("notInReport")).superAdmin).describedAs("a Directory fact: the report has no say").isTrue()
        assertThat(bySeat.getValue(seat("notInReport")).lastSignInAt).isEqualTo(signedIn)
    }

    // ---- Admin status from the Directory (live scan, 2026-10-13) ----

    private fun judgeWithDirectory(rows: List<UsageReportRow>, seats: List<String>, directory: Map<String, Boolean>) =
        engine.judge(
            tenant, ::seatIdFor, seats.map(::seat), UsageReport(LocalDate.of(2026, 9, 16), rows),
            directoryAdmin = directory.mapKeys { seat(it.key) },
        ).associateBy { it.seatId }

    @Test
    fun `an admin the Directory names counts as one even when the report left out the role count`() {
        val noRoles = fullRow - ADMIN_ROLES
        val bySeat = judgeWithDirectory(listOf(UsageReportRow("a", noRoles), UsageReportRow("b", noRoles)), listOf("a", "b"), mapOf("a" to true))

        assertThat(bySeat.getValue(seat("a")).admin).isTrue()
        assertThat(bySeat.getValue(seat("a")).adminRoles).describedAs("the report's own value stays as Google sent it").isNull()
        assertThat(bySeat.getValue(seat("b")).admin).describedAs("neither source said").isNull()

        val summary = engine.summarise(bySeat.values.toList())
        assertThat(summary.admins).isEqualTo(Tally(1, 0, 1))
        assertThat(summary.adminsTwoSvEnrolled).isEqualTo(Tally(1, 0, 0))
    }

    @Test
    fun `the Directory, read live, wins over the report's older role count`() {
        val bySeat = judgeWithDirectory(
            listOf(UsageReportRow("demoted", fullRow), UsageReportRow("promoted", fullRow + (ADMIN_ROLES to "0"))),
            listOf("demoted", "promoted"),
            mapOf("demoted" to false, "promoted" to true),
        )
        assertThat(bySeat.getValue(seat("demoted")).admin).isFalse()
        assertThat(bySeat.getValue(seat("promoted")).admin).isTrue()
    }

    @Test
    fun `without a Directory answer, admin status is the report's role count`() {
        val bySeat = judgeWithDirectory(
            listOf(UsageReportRow("a", fullRow), UsageReportRow("b", fullRow + (ADMIN_ROLES to "0"))), listOf("a", "b", "absent"), emptyMap(),
        )
        assertThat(bySeat.getValue(seat("a")).admin).isTrue()
        assertThat(bySeat.getValue(seat("b")).admin).isFalse()
        assertThat(bySeat.getValue(seat("absent")).admin).isNull()
    }

    @Test
    fun `it asks only for the seven documented Accounts parameters`() {
        assertThat(HygieneEngine.PARAMETERS).hasSize(7).allMatch { it.startsWith("accounts:") }
    }

    @Test
    fun `suspended and archived accounts are marked, and left out of every tally`() {
        // B7: a suspended or archived account cannot sign in, so its missing 2SV or weak password
        // is not a live risk. Counting it inflated "not enrolled in 2SV" and "weak password".
        val weak = fullRow + (TWO_SV_ENROLLED to "false") + (PASSWORD_STRENGTH to "WEAK")
        val seats = engine.judge(
            tenant, ::seatIdFor, listOf("live", "gone", "kept").map(::seat),
            UsageReport(LocalDate.of(2026, 9, 16), listOf("live", "gone", "kept").map { UsageReportRow(it, weak) }),
            suspended = setOf(seat("gone")), archived = setOf(seat("kept")),
        )
        assertThat(seats.single { it.seatId == seat("gone") }.suspended).isTrue()
        assertThat(seats.single { it.seatId == seat("kept") }.archived).isTrue()

        val sum = engine.summarise(seats)
        assertThat(sum.seatCount).isEqualTo(1)
        assertThat(sum.twoSvEnrolled.no).isEqualTo(1)
        assertThat(sum.strongPassword.no).isEqualTo(1)
        assertThat(sum.suspendedCount).isEqualTo(1)
        assertThat(sum.archivedCount).isEqualTo(1)
    }
}
