# Agent step 3a — controller rulings, preserved

Agent step 3a (the weekly briefing on at upgrade, "what I did", the quiet week, approval from the email
by a signed confirm page, the domain profile on Home; [spec](../superpowers/specs/2026-11-07-agent-step3-design.md);
plan `docs/superpowers/plans/2026-11-07-agent-step3a.md`) was built on branch `agent-step3a` on 2026-11-07. The SDD
scratch ledger is not kept, so the rulings that shaped the plan or the build are preserved here, with what each costs if wrong.
Numbering continues [the 2026-11-05 findings record](2026-11-05-agent-findings-rulings.md), which ends at 134 (it continues the step 2 record, which ends at 94). The format follows it.

## Decisions made in planning

135. **The confirm page is server-rendered, not an SPA route.** `/agent/a?t=` is answered by a controller that writes the HTML itself, so a signed-out admin, a mail scanner and a crawler that runs no JavaScript all get the same page, and the page needs no session. A GET only reads. Costs if wrong: the page cannot share the app's components and its look is kept in step by hand.

136. **Auto-enable only on a subscription, checked at checkout sync and on Home.** The weekly briefing is switched on (`WeeklyOnUpgrade`) only for a tenant with a real paid subscription: never with billing off, never for a complimentary domain, never over an explicit off (Rule 4). Home repeats the check as a fallback for a sync that was missed. Costs if wrong: a paying admin who never opens Home or syncs gets no weekly until they switch it on.

137. **DONE is never model text.** The "What I did" part is built from the action records and their proposals' figures, rendered by the template, even when `AI_ENABLED` is on. A figure of what was changed must be traceable to the approved proposals and to the actions that ran (Rule 9). Costs if wrong: the part reads flatter than a reworded one.

138. **A quiet week needs a previous real weekly.** The one-line quiet message is sent only when the tenant has had a real weekly before (`lastBriefingSentAt`; since ruling 157 `lastBriefingQueuedAt`, the same rows), so a first or sample briefing is never replaced by "nothing new". Costs if wrong: a tenant with no earlier weekly gets an empty-looking first message instead of a line.

139. **The batch is frozen at queue time and capped at 50.** The ids behind "approve all N releases" are fixed when the message is queued (`batchProposalIds`) and the page shows what is still approvable; at most 50 go in one batch, as the executor runs at most that many in a day. Costs if wrong: a proposal that arrives after queueing waits for the next message.

140. **Confirm links only for `RELEASE_LICENCE`.** Suspensions are off in production (ruling 91), and a `REVIEW` is the admin's own action in the console, so the email offers a link only for a release. Costs if wrong: those kinds are decided in the app, one click further.

141. **SES overwrites Message-ID, so `sent_message_id` is recorded and 3b matches by Reply-To token.** Amazon SES replaces the header we set, so the id the app stored matches nothing a reply carries. 3a records the id SES returned (`SesMessageIds.header`); step 3b will match a reply by a token in the Reply-To address, not by In-Reply-To. Costs if wrong: reply matching built on the wrong header would drop every reply.

## Decisions made in the build

142. **`BriefingFacts.approveFromEmail` drives the PROPOSE lead.** The lead is facts-only by design, so the composer sets `approveFromEmail: Boolean = false` (outside `stable()`) when confirm links are on, and the lead's wording changes with it. Costs if wrong: one more field in frozen facts.

143. **Existing subscribers are switched on at their first Home visit.** The spec's Home fallback is the same conditions as the sync, so a tenant already paying when this ships is switched on once. Billing is dark until 15 November 2026, so the only paying tenant is the owner's own, and the recipient is the connected admin; every message carries an unsubscribe. Costs if wrong: the owner's tenant gets one weekly briefing it did not ask for, unsubscribable.

144. **The DONE part reads actions by `finished_at`, with no cap (`ActionRepository.finishedBetween`).** The plan's `recent(tenant, start, 200)` windows on `started_at` and caps rows, which would miss a long-running action and under-count a week. The executor runs at most 50 actions a day, so a week is bounded. Spec §1.2 says "actions finished since"; Rule 9 forbids an under-counted figure. Costs if wrong: one more repository method.

145. **A done-only weekly is headed "What I did on <domain>".** When the only part is what was done, the headline says so instead of promising savings. Costs if wrong: a headline to reword.

146. **The quiet line's figure is over every open proposal, and only when all are priced in one currency.** `BriefingFacts.openProposalsMonthlyMinor: Long? = null` (outside `stable()`) is computed over all open proposals, not the five listed, and is null unless every one is priced in the facts' currency; the quiet line says "worth X" only from it. Rules 3 and 9 forbid an understated or a converted figure. Costs if wrong: one more facts field, and a quiet line without a figure when any proposal is unpriced.

147. **The names-off page answers 200 "Decide in the app", with no address.** Spec §2.3 asks for a page refused without detail that links to the app; the status code is not the contract, the absence of detail is. Costs if wrong: a 200 where a 4xx was imagined.

148. **A replaced admin's link shows no seat, and `decide()` refuses a replaced decider on email channels under the lock.** A former admin keeps the old address in the link but must not read current seat state, so GET and an empty-batch POST show nothing and `decide()` refuses on `EMAIL`-type channels inside the tenant lock (`isReplaced`). Least disclosure; the service already checks under the lock, so no decision can slip. Costs if wrong: a former admin sees "sign in to decide" instead of a state they can no longer act on.

149. **The confirm page says "No activity for N days", not a last-activity date.** Spec §2.3 narrowed: the same fact, the date is derivable, and one finding lookup serves it. Costs if wrong: one more line on the page later.

150. **`ProfileDto.seats` is every seat the scan saw.** Judged and not judged together, with `notJudged` the unknown count, so the card can say "{seats − notJudged} of {seats} seats judged". Costs if wrong: a relabel.

151. **The upgrade notice and the profile card sit under the savings number, with the card's state held in Home (`useProfileCard`).** Home's `belowNumber` slot, not `AgentPanel` above it, because Rule 4 keeps the number first. The state lives in Home so a repricing after a saved plan does not remount the card and lose it. Costs if wrong: the notice is less prominent.

## Decisions made in the final review's fix wave (2026-11-08)

152. **Unsubscribing from the sample stores the weekly as explicitly off.** The sample's link (no routine row, token for the connected admin) used to change nothing, so the absent row stayed the default that the first paid subscription switches on, and the weekly came on for an address that had asked to stop. It now writes a disabled `WEEKLY_BRIEFING` row for that admin, which ends every later upgrade check and every later sample (Rule 4). Costs if wrong: an admin who unsubscribed from the sample and later wants the weekly switches it on in Settings.

153. **Only the connected admin's session switches the weekly on at upgrade, addressed to the connected address.** `GET /agent/home` is not a write, so `CurrentAdminGuard` does not cover it, and an earlier admin's session could create the row for itself. `WeeklyOnUpgrade` now proceeds only when the session's address is the credential's (the rule of `ProposalDecisionService.isReplaced`), and addresses the routine to the credential's address. Costs if wrong: a paying domain whose payer is not the connected admin gets no weekly until the connected admin visits Home or switches it on.

154. **The DONE figure is stated only when every counted release is priced in the facts' currency.** Otherwise the lead says the count and how many could not be priced ("I released 3 licences you approved; 1 of them we could not price."), never a subtotal, which would read as the whole (Rule 3). The facts' all-priced wording on the Flexible plan is unchanged. The proposals' provenance travels through (`DoneFigure.estimated`), so a figure fed by a list price brings the email's list-price note even when the scan's own figure does not. A proposal in another currency counts as unpriced: nothing is converted. Costs if wrong: an admin with one unpriced release sees no figure for that week's releases.

155. **CHANGES subtracts Radar's releases from the change set's own window, not the DONE window.** Rescans run on a rolling seven days, not on Mondays, so a release the previous briefing already reported can sit between this briefing's two scans. The composer reads `finishedBetween(tenant, change.from.startedAt, change.to.startedAt)` and passes it as `BriefingInputs.radarReleasesInChange`, used only for the subtraction. A release finishing while the later scan runs (after its start) is not in that window; scans take minutes and actions are rare, so that is left. Costs if wrong: such a release is said in both parts once.

156. **A week is quiet only when the change set reaches back to the previous briefing.** CHANGES compares only the last two scans; after a manual scan mid-week, an empty change set says nothing about what moved before it. Quiet now also needs `change == null || change.from.startedAt` not after the previous briefing; otherwise the normal briefing goes. The normal briefing still reports only the last two scans' changes, as before. Costs if wrong: a week with an extra scan gets the full briefing instead of one line.

157. **The DONE window runs from the previous weekly's compose time.** A window ended at compose time `now` but the next one started at the previous `sent_at`, so actions finishing between queueing and sending were in neither. The weekly's `agent_message.created_at` is now the composer's `now` (passed to `enqueue`), and both the next DONE window and quiet's `previousBriefingAt` start there (`lastBriefingQueuedAt`, over the same sent rows as `lastBriefingSentAt`). `finishedBetween` includes both bounds, so an action finishing at the exact microsecond of a compose is counted in both weeks; that is accepted over losing one. Costs if wrong: in a harness whose clock is moved, `created_at` follows the moved clock.

158. **The confirm page uses the app's `Referrer-Policy: same-origin`, with no override.** `no-referrer` on top made older browsers send `Origin: null` on the page's own form POST, which `SameOriginWriteFilter` refuses; it also sent two values. `same-origin` still keeps the token out of every other site's logs. Costs if wrong: the token reaches our own pages' referrers, which already hold the session.

159. **Every summed monthly figure carries the plan's qualifier.** The batch line, the confirm page's "Together: …" line and the DONE figure now say what the single lines say for the plan declared now (`BriefingEmail.planTiming`): nothing on Flexible (the confirm page says "starting this month", as its lines do), "at renewal if you renew for fewer licences" on an annual plan, "if you're on the Flexible plan" when undeclared (CLAUDE.md Risk 1). Costs if wrong: longer lines.

160. **Switching a routine on in the app makes it the app's.** `AgentRoutineRepository.set` writes `set_via = 'APP'` on every enable and keeps it on a disable, so a row that came on with the subscription, was switched off and then on again in Settings no longer reads as the upgrade's. Costs if wrong: none known; the first-weekly "came on with your subscription" line already required no earlier briefing.

161. **The subscription check behind auto-enable reads only what it needs.** `BillingService.paidBySubscription` no longer builds the full billing status (licensed users, tier, prices) on every Home visit: billing active, not complimentary, and the stored subscription's status in `PAID_STATUSES`, which `EntitlementRules.isPaid` counts as paid. Same answers. Costs if wrong: the two definitions must be kept in step by hand.

162. **The profile's idle list shows only seats that hold a licence, the tenant's currency first.** A dormant seat holding no licence costs nothing to leave alone, so asking about it is noise. Seats are ordered by figure within the tenant's currency, then figures kept in another currency, then unpriced, never comparing amounts across currencies. "1 admin role" is singular. Costs if wrong: a seat with a figure in an old currency sits below smaller ones.

163. **The first weekly's DONE window reaches back to its change set's first scan.** With no earlier briefing the window was the last seven days, while the CHANGES part leaves every Radar release between the change's two scans to the DONE part (ruling 152's subtraction). A release Radar finished more than seven days before the first weekly, inside that change window, was then in neither part. The start is now the earlier of seven days ago and the change's first scan; "Since <date>" names that start. Later weeklies are unchanged: each starts at the previous weekly's compose time, so the chain stays continuous. Costs if wrong: a first weekly after a long gap names an earlier "since" date.
