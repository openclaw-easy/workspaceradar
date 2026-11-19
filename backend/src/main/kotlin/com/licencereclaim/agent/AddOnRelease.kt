package com.licencereclaim.agent

import java.util.UUID

/**
 * Ruling 197: an add-on release is a release resting on an `ADDON_ON_IDLE_SEAT` finding (rulings 179, 194), told apart as
 * [OpenProposalFigures] tells them apart. Its add-on is billed as its own subscription, on a plan and a renewal the app
 * does not know, so no screen, page or email words its figure on the Workspace plan's timing, and no plan-qualified sum
 * includes it.
 */
object AddOnRelease {
    /** [p] is an add-on release; [rested] holds at least the findings it rests on (any others are ignored). */
    fun of(p: Proposal, rested: Collection<Finding>): Boolean =
        p.kind == ProposalKind.RELEASE_LICENCE && rested.any { it.kind == FindingKind.ADDON_ON_IDLE_SEAT && it.id in p.findingIds }

    /** The ids of the add-on releases among [proposals], given the findings they rest on. */
    fun ids(proposals: Collection<Proposal>, findings: Collection<Finding>): Set<UUID> {
        val addOnFindings = findings.filter { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }.mapTo(HashSet()) { it.id }
        return proposals.filter { p -> p.kind == ProposalKind.RELEASE_LICENCE && p.findingIds.any(addOnFindings::contains) }.mapTo(HashSet()) { it.id }
    }
}
