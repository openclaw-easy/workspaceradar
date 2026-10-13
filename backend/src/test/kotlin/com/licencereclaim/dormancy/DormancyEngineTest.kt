package com.licencereclaim.dormancy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class DormancyEngineTest {

    private val engine = DormancyEngine()
    private val snapshot: LocalDate = LocalDate.of(2026, 9, 16)
    private val threshold = 90
    private val sampled = setOf(snapshot, snapshot.minusDays(30), snapshot.minusDays(60), snapshot.minusDays(90))

    private fun at(date: LocalDate): Instant = date.atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun input(
        createdAt: Instant = at(snapshot.minusDays(400)),
        suspended: Boolean = false,
        signals: List<ActivitySignal> = emptyList(),
        fetched: Set<LocalDate> = sampled,
        present: Boolean = true,
        inSnapshot: Boolean = present,
        complete: Set<LocalDate> = fetched,
    ) = SeatActivityInput(
        seatId = UUID.randomUUID(),
        createdAt = createdAt,
        suspended = suspended,
        signals = signals,
        sampledDates = sampled,
        fetchedDates = fetched,
        presentInAnyReport = present,
        presentInSnapshotReport = inSnapshot,
        completeDates = complete,
    )

    // ---- Partly landed reports (live scan, 2026-10-13) ----

    private val idleSince200 = listOf(ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(200))))

    /** Active for certain, but its last activity is a lower bound: the missing part may hold a later one. */
    @Test
    fun `on a partly landed snapshot, activity it does show makes the seat active, at degraded confidence`() {
        val verdict = engine.judge(
            input(
                signals = listOf(ActivitySignal("chat:num_28day_conversations_read", snapshot, at(snapshot.minusDays(27)))),
                complete = sampled - snapshot,
            ),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `activity on a fully landed snapshot stays full confidence, even when an older date was partial`() {
        val verdict = engine.judge(
            input(
                signals = listOf(ActivitySignal("chat:num_28day_conversations_read", snapshot, at(snapshot.minusDays(27)))),
                complete = sampled - snapshot.minusDays(60),
            ),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
    }

    /** The application still missing may be exactly where this person works: never dormant. */
    @Test
    fun `on a partly landed snapshot, a seat showing no activity is unknown, never dormant`() {
        for (complete in listOf(sampled - snapshot, emptySet())) {
            val verdict = engine.judge(input(signals = idleSince200, complete = complete), snapshot, threshold)
            assertThat(verdict.state).describedAs("complete=%s", complete).isEqualTo(DormancyState.UNKNOWN)
            assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
        }
    }

    @Test
    fun `a partly landed older date degrades a dormant verdict, as a missing one does, but does not prevent it`() {
        val verdict = engine.judge(input(signals = idleSince200, complete = sampled - snapshot.minusDays(60)), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `with every report fully landed, the same idle seat is dormant at full confidence`() {
        val verdict = engine.judge(input(signals = idleSince200), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
    }

    @Test
    fun `partial data changes neither the suspended rule nor the new-account rule`() {
        val noneComplete = emptySet<LocalDate>()
        assertThat(engine.judge(input(suspended = true, complete = noneComplete), snapshot, threshold).state)
            .isEqualTo(DormancyState.DORMANT)
        val young = engine.judge(input(createdAt = at(snapshot.minusDays(9)), complete = noneComplete), snapshot, threshold)
        assertThat(young.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(young.determiningSignal).isEqualTo("accounts:creation_time")
    }

    @Test
    fun `a date cannot be complete without having been fetched`() {
        assertThatThrownBy { engine.judge(input(fetched = sampled - snapshot, complete = sampled), snapshot, threshold) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a seat missing from the newest report is unknown, not dormant on older data`() {
        // B3: an older report showed the seat idle, but the snapshot-date report, which was
        // fetched, does not mention it. Current data is missing, which is not dormancy.
        val verdict = engine.judge(
            input(
                signals = listOf(ActivitySignal("accounts:last_login_time", snapshot.minusDays(60), at(snapshot.minusDays(200)))),
                inSnapshot = false,
            ),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.UNKNOWN)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `a seat missing from the newest report but active in an older one inside the window is still active`() {
        val verdict = engine.judge(
            input(
                signals = listOf(ActivitySignal("gmail:timestamp_last_interaction", snapshot.minusDays(30), at(snapshot.minusDays(31)))),
                inSnapshot = false,
            ),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
    }

    /**
     * Changed by the pre-launch audit, 2026-10-02. This used to expect DORMANT/DEGRADED, on the
     * reasoning that the missing date already degraded the verdict. But the snapshot report is
     * the only one carrying the most recent ~30 days of activity timestamps: without it a user
     * who came back last week looks idle on the older reports alone, and that seat was priced
     * into the headline figure. Without the snapshot report there is no current data, so the
     * seat is UNKNOWN -- the same rule as 4b, whether or not the seat "appears" in it.
     */
    @Test
    fun `when the snapshot report itself was not fetched, an idle-looking seat is unknown, not dormant`() {
        for (inSnapshot in listOf(true, false)) {
            val verdict = engine.judge(
                input(
                    signals = listOf(ActivitySignal("accounts:last_login_time", snapshot.minusDays(30), at(snapshot.minusDays(200)))),
                    fetched = sampled - snapshot,
                    inSnapshot = inSnapshot,
                ),
                snapshot, threshold,
            )
            assertThat(verdict.state).isEqualTo(DormancyState.UNKNOWN)
            assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
        }
    }

    @Test
    fun `without the snapshot report, suspended, new and visibly active seats are still judged`() {
        val withoutSnapshot = sampled - snapshot
        assertThat(engine.judge(input(suspended = true, fetched = withoutSnapshot), snapshot, threshold).state)
            .isEqualTo(DormancyState.DORMANT)
        assertThat(engine.judge(input(createdAt = at(snapshot.minusDays(5)), fetched = withoutSnapshot), snapshot, threshold).state)
            .isEqualTo(DormancyState.ACTIVE)
        val active = input(
            signals = listOf(ActivitySignal("drive:timestamp_last_active_usage", snapshot.minusDays(30), at(snapshot.minusDays(31)))),
            fetched = withoutSnapshot,
        )
        assertThat(engine.judge(active, snapshot, threshold).state).isEqualTo(DormancyState.ACTIVE)
    }

    @Test
    fun `a signal inside the threshold makes the seat active`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("gmail:timestamp_last_interaction", snapshot, at(snapshot.minusDays(3))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.determiningSignal).isEqualTo("gmail:timestamp_last_interaction")
        assertThat(verdict.daysInactive).isEqualTo(3)
    }

    /**
     * 2026-10-10 audit: a leaver's mailbox goes on receiving newsletters. Mail arriving is not
     * the person doing anything, so it never rescues a seat from DORMANT, nor becomes the
     * verdict's last activity.
     */
    @Test
    fun `a signal that does not count as use never makes a seat active`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("gmail:num_emails_received", snapshot, at(snapshot), countsAsUse = false),
                ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(200))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.determiningSignal).isEqualTo("accounts:last_login_time")
        assertThat(verdict.lastActivityAt).isEqualTo(at(snapshot.minusDays(200)))
    }

    @Test
    fun `the most recent signal wins when several report activity`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(40))),
                ActivitySignal("drive:timestamp_last_active_usage", snapshot, at(snapshot.minusDays(2))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.determiningSignal).isEqualTo("drive:timestamp_last_active_usage")
        assertThat(verdict.daysInactive).isEqualTo(2)
    }

    @Test
    fun `activity older than the threshold does not rescue the seat`() {
        val verdict = engine.judge(
            input(signals = listOf(
                ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(120))),
            )),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.daysInactive).isEqualTo(120)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
    }

    @Test
    fun `no activity with every sample date fetched is dormant with high confidence`() {
        val verdict = engine.judge(input(), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.HIGH)
        assertThat(verdict.lastActivityAt).isNull()
        assertThat(verdict.daysInactive).isNull()
    }

    @Test
    fun `a missing sample date degrades confidence but stays dormant`() {
        val verdict = engine.judge(
            input(fetched = sampled - snapshot.minusDays(60)),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `a seat absent from every report is unknown, never dormant`() {
        val verdict = engine.judge(input(present = false), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.UNKNOWN)
    }

    @Test
    fun `a seat created inside the threshold window is too new to judge`() {
        val verdict = engine.judge(
            input(createdAt = at(snapshot.minusDays(10)), present = false),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.determiningSignal).isEqualTo("accounts:creation_time")
    }

    @Test
    fun `a suspended seat is dormant and flagged`() {
        val verdict = engine.judge(input(suspended = true), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.suspended).isTrue()
    }

    @Test
    fun `suspension beats the too-new rule`() {
        val verdict = engine.judge(
            input(createdAt = at(snapshot.minusDays(5)), suspended = true),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
        assertThat(verdict.suspended).isTrue()
    }

    @Test
    fun `a signal that reported no interaction does not count as activity`() {
        val verdict = engine.judge(
            input(signals = listOf(ActivitySignal("gmail:timestamp_last_interaction", snapshot, null))),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
    }

    @Test
    fun `rejects a threshold below 30 or above 180`() {
        assertThatThrownBy { engine.judge(input(), snapshot, 29) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { engine.judge(input(), snapshot, 181) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a signal exactly on the cutoff still counts as active`() {
        val verdict = engine.judge(
            input(signals = listOf(ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(90))))),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
    }

    @Test
    fun `a signal one day past the cutoff is dormant`() {
        val verdict = engine.judge(
            input(signals = listOf(ActivitySignal("accounts:last_login_time", snapshot, at(snapshot.minusDays(91))))),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.DORMANT)
    }

    @Test
    fun `a seat created exactly on the cutoff is too new to judge`() {
        val verdict = engine.judge(input(createdAt = at(snapshot.minusDays(90))), snapshot, threshold)
        assertThat(verdict.state).isEqualTo(DormancyState.ACTIVE)
        assertThat(verdict.determiningSignal).isEqualTo("accounts:creation_time")
    }

    @Test
    fun `accepts both ends of the permitted threshold range`() {
        assertThat(engine.judge(input(), snapshot, 30).thresholdDays).isEqualTo(30)
        assertThat(engine.judge(input(), snapshot, 180).thresholdDays).isEqualTo(180)
    }

    @Test
    fun `an unknown seat reports degraded confidence when a sample date was missed`() {
        val verdict = engine.judge(
            input(fetched = sampled - snapshot.minusDays(60), present = false),
            snapshot, threshold,
        )
        assertThat(verdict.state).isEqualTo(DormancyState.UNKNOWN)
        assertThat(verdict.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `the verdict carries the seat it judged`() {
        val seatId = UUID.randomUUID()
        val verdict = engine.judge(input().copy(seatId = seatId), snapshot, threshold)
        assertThat(verdict.seatId).isEqualTo(seatId)
    }
}
