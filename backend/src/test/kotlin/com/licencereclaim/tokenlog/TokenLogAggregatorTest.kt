package com.licencereclaim.tokenlog

import com.licencereclaim.google.TokenEvent
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.google.TokenLogRead
import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.persistence.TokenLogScanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Token log spec §2.1-§2.2 and §3, rulings 808 to 810, 815, 821, 824: per-app counts, ordering and the states read from a row. */
class TokenLogAggregatorTest {
    private var n = 0
    private fun ev(name: String, day: Int, client: String? = "zoom-id", app: String? = "Zoom", person: String? = "p1") =
        TokenEvent("k${n++}", name, Instant.parse("2026-11-01T10:00:00Z").plusSeconds(day * 86_400L), client, app, person)

    @Test
    fun `counts per app, distinct people, last dates, no people count for removals, the latest name shown`() {
        val agg = TokenLogAggregator.aggregate(listOf(
            ev("request", 1, person = "p1"), ev("request", 3, person = "p1"), ev("request", 2, person = "p2"),
            ev("authorize", 5, person = "p3", app = "Zoom Workplace"), ev("authorize", 4, person = "p3"),
            ev("revoke", 6, person = "p9", app = null), ev("revoke", 7, person = "p9", app = null),
        ))
        val zoom = agg.apps.single()
        assertThat(zoom.clientId).isEqualTo("zoom-id")
        assertThat(zoom.appName).describedAs("the latest event's name").isEqualTo("Zoom Workplace")
        assertThat(zoom.requests to zoom.requesters).isEqualTo(3 to 2)
        assertThat(zoom.lastRequestedAt).isEqualTo(Instant.parse("2026-11-04T10:00:00Z"))
        assertThat(zoom.grants to zoom.granters).isEqualTo(2 to 1)
        assertThat(zoom.revokes).isEqualTo(2)
        assertThat(zoom.lastRevokedAt).isEqualTo(Instant.parse("2026-11-08T10:00:00Z"))
        assertThat(agg.unattributed).isZero()
    }

    @Test
    fun `an app without a client ID is keyed by its lower-cased name, an event naming no app is unattributed, a key counts once`() {
        val dup = ev("request", 1, client = null, app = "Slack")
        val agg = TokenLogAggregator.aggregate(listOf(
            dup, dup, ev("request", 2, client = null, app = " slack ", person = "p2"), ev("authorize", 1, client = null, app = null),
            ev("authorize", 1, client = null, app = "  "),
        ))
        val slack = agg.apps.single()
        assertThat(slack.clientId).isNull()
        assertThat(slack.requests to slack.requesters).isEqualTo(2 to 2)
        assertThat(agg.unattributed).isEqualTo(2)
        assertThat(agg.unattributedByName).describedAs("ruling 830: per name").containsExactlyEntriesOf(mapOf("authorize" to 2))
    }

    @Test
    fun `ruling 830 (review I1) - events naming no app are counted per name, so a part with none of its own can still say nobody`() {
        val agg = TokenLogAggregator.aggregate(listOf(
            ev("request", 1, client = null, app = null), ev("request", 2, client = null, app = null),
            ev("revoke", 1, client = null, app = null), ev("authorize", 3),
        ))
        assertThat(agg.unattributedByName).containsExactlyInAnyOrderEntriesOf(mapOf("request" to 2, "revoke" to 1))
        assertThat(agg.apps.single().grants).isOne()
    }

    @Test
    fun `ruling 831 (review M3) - requests and grants that named nobody are counted, so the people count can say at least`() {
        val agg = TokenLogAggregator.aggregate(listOf(
            ev("request", 1, person = "p1"), ev("request", 2, person = null), ev("request", 3, person = null),
            ev("authorize", 1, person = null), ev("authorize", 2, person = "p2"),
        ))
        val row = agg.apps.single()
        assertThat(row.requesters to row.unidentifiedRequests).isEqualTo(1 to 2)
        assertThat(row.granters to row.unidentifiedGrants).isEqualTo(1 to 1)
    }

    @Test
    fun `a person not identified counts as a request but not as a person`() {
        val agg = TokenLogAggregator.aggregate(listOf(ev("request", 1, person = null), ev("request", 2, person = null)))
        assertThat(agg.apps.single().let { it.requests to it.requesters }).isEqualTo(2 to 0)
    }

    @Test
    fun `ruling 815 - most asked first, then most granted, then the latest change, then the name`() {
        val agg = TokenLogAggregator.aggregate(listOf(
            ev("authorize", 9, client = "b", app = "B", person = "p1"),
            ev("request", 1, client = "a", app = "A", person = "p1"), ev("request", 1, client = "a", app = "A", person = "p2"),
            ev("request", 1, client = "c", app = "C", person = "p1"),
            ev("revoke", 2, client = "d", app = "D"), ev("revoke", 8, client = "e", app = "E"),
        ))
        assertThat(agg.apps.map { it.appName }).containsExactly("A", "C", "B", "E", "D")
    }

    private fun scan(fetched: Boolean = true, reason: String? = null, read: Set<String> = TokenLogEvents.NAMES.toSet(), partial: Set<String> = emptySet(), notReadable: Set<String> = emptySet()) =
        TokenLogScanRecord(fetched, reason, Instant.EPOCH, Instant.EPOCH, read, partial, TokenLogEvents.NAMES.toSet() - read - partial - notReadable, notReadable, 0, 0, 0, 0, 0)

    @Test
    fun `the view - OFF, WAITING, no row is UNREAD, refused, unread, read in full, and partial`() {
        assertThat(TokenLogView.state(scan(), finished = true, enabled = false)).isEqualTo(TokenLogState.OFF)
        assertThat(TokenLogView.state(scan(), finished = false, enabled = true)).isEqualTo(TokenLogState.WAITING)
        assertThat(TokenLogView.state(null, finished = true, enabled = true)).isEqualTo(TokenLogState.UNREAD)
        val refused = scan(fetched = false, reason = "${TokenLogRead.REFUSED}:HTTP_403:forbidden", read = emptySet())
        assertThat(TokenLogView.state(refused, true, true)).isEqualTo(TokenLogState.REFUSED)
        assertThat(TokenLogView.refusedReason(refused)).isEqualTo("403 forbidden")
        assertThat(TokenLogView.refusedReason(scan(fetched = false, reason = "REFUSED:HTTP_400", read = emptySet()))).isEqualTo("400")
        assertThat(TokenLogView.refusedReason(scan())).isNull()
        assertThat(TokenLogView.state(scan(fetched = false, reason = "PERMISSION_DENIED", read = emptySet()), true, true)).isEqualTo(TokenLogState.UNREAD)
        assertThat(TokenLogView.state(scan(), true, true)).isEqualTo(TokenLogState.READ)
        val partial = scan(read = setOf("request"), partial = setOf("authorize"), notReadable = setOf("revoke"))
        assertThat(TokenLogView.state(partial, true, true)).isEqualTo(TokenLogState.PARTIAL)
        assertThat(TokenLogView.nameState(partial, "request")).isEqualTo(TokenNameRead.READ)
        assertThat(TokenLogView.nameState(partial, "authorize")).isEqualTo(TokenNameRead.PARTIAL)
        assertThat(TokenLogView.nameState(partial, "revoke")).isEqualTo(TokenNameRead.NOT_READABLE)
        assertThat(TokenLogView.nameState(scan(read = emptySet()), "request")).isEqualTo(TokenNameRead.UNREAD)
        assertThat(TokenLogView.nameState(null, "request")).isEqualTo(TokenNameRead.UNREAD)
    }
}
