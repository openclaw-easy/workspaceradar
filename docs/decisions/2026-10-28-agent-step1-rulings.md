# Agent step 1 — controller rulings, preserved

Agent step 1 ([spec](../superpowers/specs/2026-10-28-workspace-agent-design.md), plan
`docs/superpowers/plans/2026-10-28-agent-step1.md`) was built on branch `agent-step-1` on
2026-10-28. The SDD scratch ledger is not kept, so the rulings that changed the plan or the spec
are preserved here, one line each. Read them before changing the matching code: several look
wrong until you know why.

1. **Migration numbering.** Agent core is V24, the digest's contract migration V25, sessions V26 (the plan had them in another order; Flyway refuses an older version applied after a newer one). A local dev database migrated before the V26→V25 rename needs a reset.
2. **Digest deleted.** With no real users yet (owner, 2026-10-28), the change digest (package, `digest_outbox`, the two tenant columns, controller, History switch, tests) was deleted outright rather than kept beside the agent; the agent's `CHANGES` routine replaces it. It can be restored from git history.
3. **Figure kinds are not additive.** `FindingKind.carriesFigure` says a kind has a figure; only `IDLE_KINDS` (`DORMANT_SEAT` + `SUSPENDED_STILL_LICENSED`) may be summed, so no seat is ever counted twice.
4. **Releases priced per licence.** A multi-licence seat gets one `RELEASE_LICENCE` per licence, each with its own figure and realisability from `details["lines"]`; any unpriced licence on the seat means no release is proposed for it.
5. **`REVIEW` keys by finding kind.** A `REVIEW` proposal's key carries the finding kind it is about as a fourth segment, so reviews on the same subject for different reasons never collide.
6. **`keepOpenKeys` semantics.** Candidates whose key is kept open are skipped entirely: neither touched nor resolved.
7. **Injected time in repositories.** Reads that depend on "now" (`open(tenantId, now, today)`, `decide`, `set`) take an `Instant`/`LocalDate` from the caller, never the database clock, so tests use fixed instants.
8. **At-risk and never-used priced through `InsightPricing`.** `savings_line` holds dormant seats only, so the loader prices active seats through the same pricing the dashboard uses and merges them in.
9. **Briefing idle = the dashboard's summary.** The briefing's idle figure comes from `SavingsSummary` (`realisableNow ?: realisableAtRenewal`, unpriced count, estimate flag), so the email never contradicts the dashboard; `idleIgnored` says how many the admin told the agent to ignore.
10. **The validator owns the allowed numbers.** `BriefingValidator` derives every number the model may use from the facts itself; `BriefingFacts` has no `allowedNumbers()`.
11. **Stale-scan notice.** Every briefing says "From the scan of {date}"; when the latest scan is older than 14 days, one fixed-text "rescans are paused" notice is sent and weeklies stop until a fresh scan exists.
12. **`CHANGES` suppression rule.** A `CHANGES` email is suppressed only when `WEEKLY_BRIEFING` is on and its next period opens within 24 hours.
13. **Stable facts hash for the model.** The model writes only the headline and the NUMBER/CHANGES/WATCH leads, keyed on a hash that leaves out proposals and `idleIgnored`; the PROPOSE lead is always the template's, so a decision on a proposal never triggers a new model call.
14. **"Never" on a `REVIEW` ignores the finding.** On a review it sets the underlying findings `IGNORED`; on a release or suspension it writes `IGNORE_SEAT` and withdraws that seat's other open proposals.
15. **Home never waits on the model.** Home serves the stored text or the template and triggers generation in the background.
16. **Routines are off until switched on.** The sample briefing is the first touch (zero friction, consent); the spec's "on for paid tenants" becomes "auto-enable the weekly briefing on upgrade", in step 2.
17. **Landing copy honest for step 1.** Connect, `index.html`, the FAQ, the meta and JSON-LD, the Security screen, the guides' hint and the terms description say "today the app only reads; when approved actions arrive, nothing changes without your approval of that specific change". Revisit every "read-only" claim when step 2 ships a Google write.
