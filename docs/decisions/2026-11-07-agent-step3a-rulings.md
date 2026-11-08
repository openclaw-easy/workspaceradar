# Agent step 3a — controller rulings, preserved

Agent step 3a (the weekly briefing on at upgrade, "what I did", the quiet week, approval from the email
by a signed confirm page, the domain profile on Home; [spec](../superpowers/specs/2026-11-07-agent-step3-design.md);
plan `docs/superpowers/plans/2026-11-07-agent-step3a.md`) was built on branch `agent-step3a` on 2026-11-07. The SDD
scratch ledger is not kept, so the rulings that shaped the plan or the build are preserved here, with what each costs if wrong.
Numbering continues [the step 2 record](2026-10-31-agent-step2-rulings.md), which ends at 94. The format follows it.

## Decisions made in planning

95. **The confirm page is server-rendered, not an SPA route.** `/agent/a?t=` is answered by a controller that writes the HTML itself, so a signed-out admin, a mail scanner and a crawler that runs no JavaScript all get the same page, and the page needs no session. A GET only reads. Costs if wrong: the page cannot share the app's components and its look is kept in step by hand.

96. **Auto-enable only on a subscription, checked at checkout sync and on Home.** The weekly briefing is switched on (`WeeklyOnUpgrade`) only for a tenant with a real paid subscription: never with billing off, never for a complimentary domain, never over an explicit off (Rule 4). Home repeats the check as a fallback for a sync that was missed. Costs if wrong: a paying admin who never opens Home or syncs gets no weekly until they switch it on.

97. **DONE is never model text.** The "What I did" part is built from `action_evidence` and its facts, rendered by the template, even when `AI_ENABLED` is on. A figure of what was changed must be traceable to Google's answer (Rule 9). Costs if wrong: the part reads flatter than a reworded one.

98. **A quiet week needs a previous real weekly.** The one-line quiet message is sent only when the tenant has had a real weekly before (`lastBriefingSentAt`), so a first or sample briefing is never replaced by "nothing new". Costs if wrong: a tenant with no earlier weekly gets an empty-looking first message instead of a line.

99. **The batch is frozen at queue time and capped at 50.** The ids behind "approve all N releases" are fixed when the message is queued (`batchProposalIds`) and the page shows what is still approvable; at most 50 go in one batch, as the executor runs at most that many in a day. Costs if wrong: a proposal that arrives after queueing waits for the next message.

100. **Confirm links only for `RELEASE_LICENCE`.** Suspensions are off in production (ruling 91), and a `REVIEW` is the admin's own action in the console, so the email offers a link only for a release. Costs if wrong: those kinds are decided in the app, one click further.

101. **SES overwrites Message-ID, so `sent_message_id` is recorded and 3b matches by Reply-To token.** Amazon SES replaces the header we set, so the id the app stored matches nothing a reply carries. 3a records the id SES returned (`SesMessageIds.header`); step 3b will match a reply by a token in the Reply-To address, not by In-Reply-To. Costs if wrong: reply matching built on the wrong header would drop every reply.

## Decisions made in the build

102. **Work happens on the branch in the main checkout.** `agent-step3a` in the main checkout, not a separate worktree, so `node_modules` and the Gradle caches stay usable and master is untouched. Costs if wrong: none, the merge is the same.

103. **`BriefingFacts.approveFromEmail` drives the PROPOSE lead.** The lead is facts-only by design, so the composer sets `approveFromEmail: Boolean = false` (outside `stable()`) when confirm links are on, and the lead's wording changes with it. Costs if wrong: one more field in frozen facts.

104. **Existing subscribers are switched on at their first Home visit.** The spec's Home fallback is the same conditions as the sync, so a tenant already paying when this ships is switched on once. Billing is dark until 15 November 2026, so the only paying tenant is the owner's own, and the recipient is the connected admin; every message carries an unsubscribe. Costs if wrong: the owner's tenant gets one weekly briefing it did not ask for, unsubscribable.

105. **The DONE part reads actions by `finished_at`, with no cap (`ActionRepository.finishedBetween`).** The plan's `recent(tenant, start, 200)` windows on `started_at` and caps rows, which would miss a long-running action and under-count a week. The executor runs at most 50 actions a day, so a week is bounded. Spec §1.2 says "actions finished since"; Rule 9 forbids an under-counted figure. Costs if wrong: one more repository method.

106. **A done-only weekly is headed "What I did on <domain>".** When the only part is what was done, the headline says so instead of promising savings. Costs if wrong: a headline to reword.

107. **The quiet line's figure is over every open proposal, and only when all are priced in one currency.** `BriefingFacts.openProposalsMonthlyMinor: Long? = null` (outside `stable()`) is computed over all open proposals, not the five listed, and is null unless every one is priced in the facts' currency; the quiet line says "worth X" only from it. Rules 3 and 9 forbid an understated or a converted figure. Costs if wrong: one more facts field, and a quiet line without a figure when any proposal is unpriced.

108. **The names-off page answers 200 "Decide in the app", with no address.** Spec §2.3 asks for a page refused without detail that links to the app; the status code is not the contract, the absence of detail is. Costs if wrong: a 200 where a 4xx was imagined.

109. **A replaced admin's link shows no seat, and `decide()` refuses a replaced decider on email channels under the lock.** A former admin keeps the old address in the link but must not read current seat state, so GET and an empty-batch POST show nothing and `decide()` refuses on `EMAIL`-type channels inside the tenant lock (`isReplaced`). Least disclosure; the service already checks under the lock, so no decision can slip. Costs if wrong: a former admin sees "sign in to decide" instead of a state they can no longer act on.

110. **The confirm page says "No activity for N days", not a last-activity date.** Spec §2.3 narrowed: the same fact, the date is derivable, and one finding lookup serves it. Costs if wrong: one more line on the page later.

111. **`ProfileDto.seats` is every seat the scan saw.** Judged and not judged together, with `notJudged` the unknown count, so the card can say "{seats − notJudged} of {seats} seats judged". Costs if wrong: a relabel.

112. **The upgrade notice and the profile card sit under the savings number, with the card's state held in Home (`useProfileCard`).** Home's `belowNumber` slot, not `AgentPanel` above it, because Rule 4 keeps the number first. The state lives in Home so a repricing after a saved plan does not remount the card and lose it. Costs if wrong: the notice is less prominent.
