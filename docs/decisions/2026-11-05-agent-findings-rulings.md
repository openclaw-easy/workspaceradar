# New findings from the admin pain point research — rulings, preserved

Sections 1 to 4 of [the spec](../superpowers/specs/2026-11-05-agent-findings-design.md) (copy fixes, the
renewal reminder, super admin continuity, the storage check) were built on branch `agent-findings-2026-11`
on 2026-11-05. Nothing is deployed. Sections 5 and 6 come next and are not part of this record yet. These are
the places the code differs from the spec or says more than it does, one entry each, with what each costs if
wrong. The numbering continues from [the step 2 record](2026-10-31-agent-step2-rulings.md), and the format follows it.

## Section 1: copy

95. **"licences" outside Google's quoted option name.** The spec's unknown-plan clause reads "if you renew for fewer licenses". That word is ours, not Google's, so the copy uses the British spelling: "if you renew for fewer licences". The spelling "licenses" stays only inside the quoted option, "Auto-renew my contract with fewer licenses". Costs if wrong: one letter.

96. **The approval dialog and the report changed too.** The spec names `ProposalText.release` and `lib/mailbox.ts`. The dialog (`approveEffectText`, `lib/actions.ts`) said "14.40 EUR a month comes off the bill at renewal" right after a card that now says "only if you choose", so it gets the same step and "up to". `ReportHtml` repeated "with a shared inbox", so it says "with a Collaborative Inbox". Left alone, and listed for the owner: `BriefingTemplate.qualifier` ("the saving applies at renewal"), `lib/banked.ts` ("this comes off the bill from your renewal"), and the Connect and landing copy. They state when a saving lands rather than promise one for a named release, and the spec did not ask. Costs if wrong: those lines stay a little more certain than the release sentence.

97. **The competitor note in `CLAUDE.md` §5 is not written.** The spec asks for it, but this implementation ran on another agent's instruction, and an agent's message cannot authorise a change to `CLAUDE.md`. The note is for the owner to apply, as drafted here: "**Not for publication (2026-11-05):** SysCloud's help pages put 'no competitor joins activity to cost' in doubt. Do not publish that claim." Nothing public carries the claim. Costs if wrong: until it is applied, §5 still says no competitor joins activity to cost.

## Section 2: renewal reminder

98. **A countdown left on sends nothing once the plan is no longer annual.** The spec states the rule for offering the routine. `RoutineSwitch` alone would not stop one already on, because the scheduler's own check only looks at the date, and `RoutineStatus` promises that "not available" means nothing is sent. So `RoutineScheduler` checks the plan too, through one shared rule (`hasRenewal`). `UNKNOWN` counts as not annual: the spec says unavailable unless `ANNUAL_COMMITMENT`, and `NOT_ANNUAL` is asked before the date, since a date declared on another plan is no commitment. A message already queued when the plan changes still goes: the send-time check is about consent, and that window is usually minutes. Costs if wrong: an admin on an undeclared annual plan has to declare it before switching this on.

99. **What the lead does beyond the spec's list.** No new `BriefingFacts` field: every fact was already frozen, so older messages parse untouched. No lead at all unless the frozen facts state an annual plan, a date and the days left, and not in a sample. A figure that is null or zero is left out rather than said as "up to 0.00". The last days read "tomorrow" and "today", and on the day itself the step says "before it renews", since nothing can be done before that day. The figure carries "(estimate)" beside it when a list price fed it, and the usual list-price note still closes the email. When the headline would be "Nothing needs your attention", the routine's own name replaces it, because a step to take sits right under it. Costs if wrong: wording only.

100. **Settings asks for the routines again when a plan is saved.** The plan form sits on the same screen, so without this the countdown would keep saying "Only for an annual plan" with its switch disabled until a reload. `AgentSettings` takes the saved plan and date as `planKey`. Costs if wrong: one extra read per saved plan.

## Section 3: super admin continuity

101. **Neither finding depends on the usage report listing the seat.** The existing hygiene loop skips any seat the report left out. Both new facts are the Directory's, and a super admin missing from the report is still a super admin, so skipping it there could call a domain with two of them "sole". The report still gates them as a whole: both are in `HYGIENE_KINDS`, as the spec says, so a scan that could not read it neither finds nor resolves them. Costs if wrong: a report outage hides a Directory fact for that scan, which is the spec's choice.

102. **The age is measured from the scan's start, in whole days.** So exactly 90 days is not "over 90", and the sentence's N is the number the rule judged. With no scan start, or a sign-in later than it, no age is claimed. `FindingInputs.scannedAt` defaults to null for that reason. Costs if wrong: a finding arrives one scan later, at most.

## Section 4: storage check

103. **"An unknown edition" means any licence type other than the one Business edition.** The domain must hold exactly one SKU and it must be a `BusinessEdition`: Enterprise, Frontline or Archived User beside it could add a pool we have no figure for, which would make "tight" false. Costs if wrong: domains with a mixed licence set get no warning, and the release still works as before.

104. **Only a release of that edition's own licence gets the sentence.** The spec says a release shrinks the pool. Releasing any other SKU does not shrink this pool, so "without this licence the pool is about P GB" would be false. With rule 103 this can only arise for a licence no longer held on the scan, and it is tested. Costs if wrong: nothing visible.

105. **The seat count is the seats holding the licence on the scan, not the licences bought.** Whether a paid but unassigned licence adds to Google's pool is unverified, so a declared commitment is not added in. The pool may therefore be larger than stated on a domain with spare licences, which is why the sentence says "about", tells the admin to check, and never blocks. A negative used figure is treated as no figure. A domain of one seat states a pool of 0 GB, which is what releasing its last licence leaves. To check live, with section 5 and 6's list. Costs if wrong: a needless "check storage first" on a domain with spare licences.

106. **The sentence also lives in `OpenProposalFigures`.** That class rewrites every open release on each scan and each plan, price or currency change, so without this the sentence would be erased within a week. It reads the latest finished scan, so a later scan that measures more room, or no figure, takes the sentence back. An `APPROVED` row is left as it was approved, as before. Costs if wrong: one more read per rewrite.
