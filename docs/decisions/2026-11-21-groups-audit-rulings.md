# Groups audit rulings (2026-11-21)

Spec: `docs/superpowers/specs/2026-11-21-groups-audit-design.md`. Branch `groups-audit-2026-11`. Range 950 to 999.

950. **Its own flag and preview list, one incremental grant for both scopes.** `GROUPS_AUDIT_ENABLED` (default off) and
`GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS`, answered only by `FeatureGates.groupsAudit`, with the security reads' semantics; `GrantFeature.GROUPS_READ`
asks for both scopes together, from Security, and a grant that adds either starts a scan. Why: the scopes are unverified, so production
stays dark while the owner's domain can be filmed; one consent screen is one decision for the admin. Costs if wrong: an admin who wants
only one scope unticks the other, and the section names what is missing.

951. **Read only, pinned at build time.** `apps.groups.settings` has no read-only variant; Radar calls only `groups.get`. `ArchitectureTest`
fails if any file but the read client names a Groups path, if that file holds a mutating verb, if a file but `OAuthScopes` names a groups
scope, or if the write package names a group; a synthetic offender proves the rule bites. The offer says Google's wording before Google's
screen does. Costs if wrong: none at run time; a future group write would need an explicit change here.

952. **"Open to the internet" is join or view by anyone; posting by anyone is shown only.** `whoCanJoin=ANYONE_CAN_JOIN` or
`whoCanViewGroup=ANYONE_CAN_VIEW` raise `GROUP_OPEN_TO_INTERNET`. `ANYONE_CAN_POST` is how a support or contact address takes mail from
customers, so it is a chip, not a finding. Costs if wrong: a spam-abused open list is not raised; the chip still shows it.

953. **Caps, and "first N of M".** The list to 25 pages (5,000 groups) so M can be named; settings and members for the first 200 groups by
address; members to 5 pages a group (1,000) and 300 pages a read. A cut list says "at least M". Why: an SMB has tens of groups; the caps
keep one scan under Google's quotas and its own time. Costs if wrong: a large domain's later groups are unknown, said so, and never "fine".

954. **A 120-second budget.** No request (retry included) starts once it is spent; what was not read says `TIME_BUDGET`. 200 settings calls
a scan against the project's 100,000 a day leaves room for hundreds of weekly tenants. Costs if wrong: a slow Google leaves groups unread on
that scan; the next scan tries again.

955. **List, then settings, then members; a stop ends only its own kind.** A refusal, a token without the scope, a disabled API, the budget or
a spent retry stops every later request of that kind without asking; the members are still read when the settings fail. A 400/404 on one
group leaves that group's part unread. Costs if wrong: a transient blip on one settings call leaves the rest of the settings unread for the scan.

956. **The masks, verbatim.** `nextPageToken,groups(id,email,name,directMembersCount)`, `nextPageToken,members(id,email,role,type,status)`,
`email,whoCanJoin,whoCanViewGroup,whoCanViewMembership,whoCanPostMessage,allowExternalMembers`, and `alt=json`. Never a description,
alias, footer or delivery setting. The stub serves those and the mask must drop them.

957. **No member address leaves the client.** Each member becomes id (in memory, for the seat match only), role, type, status and the domain
of its address. The recorded `members.list` body is rebuilt to role, type, status and domain; error bodies to code, status and reasons.
Why: a group's members include outside people with no seat; Rule 9's trace needs counts and domains, not people. Costs if wrong: the evidence
cannot show which person was the leaver; the group row's seat ids can.

958. **Settings parsed defensively.** A value that is not an upper-case word is unknown (null); `allowExternalMembers` is Google's string
`"true"`/`"false"` (a JSON boolean also accepted); anything else is null. Unknown is never "closed". Costs if wrong: a group with a new value
shows "Settings not read"-like silence for that value instead of a claim.

959. **Outside domains are kept, five a group.** The admin's question is "who are these outsiders"; a domain (a partner, a consumer mail
provider) answers it without naming anyone. At most five, most members first, the rest counted. Costs if wrong: a domain naming one
person (a one-person company) is kept as a domain; the privacy policy says so.

960. **Outside means "not ours", conservatively.** A member is outside when its address's domain is none of the tenant's (the primary
domain, the roster's address domains, the groups' own domains, and their subdomains) and, for a user, its id is no directory user. `CUSTOMER`
(everyone in the domain) and a member with no readable domain are never outside. Costs if wrong: an outside member at an alias domain only a
group uses is not counted.

961. **Leavers are suspended or archived directory users; owned-by-leavers earns the finding.** Google removes a deleted user from its
groups, so the leavers still in groups are the suspended and archived ones. `GROUP_OWNED_BY_LEAVERS` needs a whole member read, at least one
owner, and every owner a leaver: once the leaver is deleted the group has no owner left. A leaver who is only a member is shown on the
row, not raised: they cannot sign in, and their licence is `SUSPENDED_STILL_LICENSED`'s. Leavers are kept as seat ids, shown as their
addresses from the seat table. Costs if wrong: a group whose other owner is an outside person still looks owned.

962. **Google's reasons as states.** `SCOPE_INSUFFICIENT` (a token minted before the grant) is `NOT_GRANTED`, never a refusal;
`SERVICE_DISABLED` (the Groups Settings API off in our own Cloud project) is `NOT_ENABLED` and logged as our error; 401/403 otherwise is
`PERMISSION_DENIED`; the rest `FAILED`. Costs if wrong: an admin sees "could not read" for our own misconfiguration; the log says why.

963. **A kind resolves only from a whole read.** `GROUP_OPEN_TO_INTERNET` resolves only when every listed group was examined and every
setting read; the two member kinds when every member list was read in full. Otherwise the kind is unavailable: an open finding stays open,
and is updated from what was read with "at least" (the scan hook's Drive rule now covers the groups kinds). Costs if wrong: a capped domain
keeps a finding open after the group was fixed, until a scan reads everything.

964. **No owner is shown, never raised.** Admin-created groups normally have no owner; admins manage them. A finding would fire for most
domains with nothing to do. Costs if wrong: a truly orphaned user-created group is a chip, not a review.

965. **One DOMAIN review per finding, no action.** Each links `https://admin.google.com/ac/groups`, carries no figure, and its text is
rewritten every scan from the finding, so the groups named are the latest scan's. Costs if wrong: none; the admin's change is their own.

966. **Group addresses in finding details, ten at most.** A group's address and name are organisation data; the review names up to ten and
counts the rest. Costs if wrong: a group named after a person carries that name; it is the organisation's own naming.

967. **No briefing part, Ask chip or Home line in this build.** The findings reach Home as chips and reviews, as the settings kinds do,
and can be muted; a counts-only briefing part is a follow-up once live data shows how noisy the kinds are. Costs if wrong: the weekly email
does not mention groups beyond what the findings already carry.

968. **V52 is expand-only; a rollback SQL for the kinds.** The tables are new and an older build never reads them, but it reads every
finding's kind with `FindingKind.valueOf`. `infra/lightsail/rollback-groups-audit.sql` deletes the three kinds' reviews and findings;
`RollbackGroupsAuditTest` runs it twice; `deploy.sh` prints the hint. Turning the flag off is the first rollback.

969. **Retention follows the scan.** No member address or outside person is stored, so the rows need no shorter life than the scan's
(12 months, the two latest complete scans always, cleared on a failed scan, deleted on disconnect).

970. **The section's grant returns marked.** Security has two read grants; the groups one returns to `/security?grant=GROUPS_READ#groups`.
`useGrantNotice` gives that notice only to the groups section and never gives the groups section another grant's notice, so a partial
settings grant is not described in the groups' words or the reverse.

971. **A grant during a scan is read by one more scan.** As ruling 538: the token was minted before the grant; the scan reads what it
started with and asks for one more when it ends (under the free-scan rule). Only one follow-up is asked, whichever grant arrived.

972. **After the token log, before the Drive read, isolated.** A failure is `FAILED` with `GROUPS_AUDIT_STAGE_ERROR`, never a failed scan;
off for the tenant the stage is never entered (no credential read, no request, no row).

973. **Google's direct member count is shown, never claimed from.** It is a string of an int64 in the docs; a value Radar cannot read is
null. Counts that drive a claim are of members actually read.

974. **Direct members only.** `includeDerivedMembership` would multiply the member pages for a rare case. A nested outside group counts as
one outside member; outside people inside a nested internal group are not counted. A live check confirms the member types.

975. **No Google write, no restricted scope.** Neither scope is a Gmail, Drive or Calendar content scope (Rule 1); the only Google writes
remain the three in `google/write/` (Rule 8).

976. **The copy names the group's own setting.** If the domain's Groups for Business sharing setting forbids outside access, Google may
still report a group's `ANYONE_*` value. Until the live check (spec §8 check 2) the review says the group's settings "let anyone on the
internet join or read"; if the check shows the domain setting wins, the copy and the rule change before the flag goes on.

## Fix wave (final review, 2026-11-21)

977. **All clear only from a read of every part (I-1).** The section is `READ` only when every listed group was examined and both the
settings and the members were read in full; settings not allowed (an unticked permission, a token without the scope) is `PARTIAL`.
The screen says "None of the groups read is open …" only for `READ` with both parts `READ`, the coverage line always says how many
settings were read ("It read none of their settings."), and every row whose settings were not read says "Settings not read". Costs if
wrong: an admin with half the grant sees "partial" where nothing is wrong; that is the truth about what Radar knows.

978. **A partial read still decides the groups it read in full (I-2).** A finding keeps every group it names (`allGroups`, up to 200).
On a scan that did not read every group, a named group read in full and found fixed is dropped, a named group not read again is carried
and counted (`notRechecked`, "Radar could not check 1 of them again on this scan."), and a newly flagged one is added. When nothing is left
to name the finding resolves, although the read was capped: every group it was about was checked. A part not read at all decides
nothing (ruling 990). Costs if wrong: an unexamined group that was never flagged stays unknown, as before; the finding was never about it.

979. **Settings and members are read group by group, and one call's retries wait at most 5 s (M-3).** All settings first let one slow
call starve every member read, always on the same tail of the alphabet. Interleaved, a budget stop leaves both parts cut at the same
group. Costs if wrong: a Google blip on one group makes that group's part unread sooner; the next scan tries again.

980. **A settings answer is read only when both deciding values parse (I-3).** `whoCanJoin` and `whoCanViewGroup` must both be a
documented-shape word (upper-cased first, as member words are); otherwise the group's settings are not read (`UNREADABLE_RESPONSE`), the
row says so and the kind cannot resolve. Ruling 958's "unknown is never closed" now holds for what follows from the values, not only
the values. Costs if wrong: a live payload in an unexpected shape shows every group as "Settings not read"; live check 2 settles it.

981. **"Anyone on the internet can join" needs both of Google's settings to say so (I-4).** `whoCanJoin=ANYONE_CAN_JOIN` counts as open
to the internet only with `allowExternalMembers` `"true"` (Google documents both: "any Internet user … can join" and whether "members
external to your organization can join"). With `"false"` or not said, the row shows a neutral chip ("Anyone can join (outside members
not allowed)" / "(outside members not stated)") and nothing is raised. `ANYONE_CAN_VIEW` alone is still open. Live check 2 now includes
this combination. Costs if wrong: if Google lets outsiders join despite `allowExternalMembers=false`, such a group is under-reported until
the live check changes the rule.

982. **"Suspended or archived", never "people who have left" (M-1).** The finding is about accounts the directory lists as suspended or
archived; a suspension may be leave or a security hold. Every chip, caption, label and the review now say "suspended or archived
accounts"; the kind keeps its name `GROUP_OWNED_BY_LEAVERS` (a stored identifier).

983. **"No owner", without "admins manage it" (M-2).** Radar does not measure who manages a group with no owner.

984. **Every listed group is ours, not only the examined ones (M-6).** The client keeps, in memory only, every listed group's id and
address domain; a member group whose id is a listed group, or whose domain is a listed group's, is never outside.

985. **Google's member `status` is no longer asked or recorded (M-9).** Nothing used it; store the minimum.

986. **The parity test compares the figures (M-7).** With the flag off, a scan's savings lines, verdicts and the list of Google calls
(the tenant's domain normalised) equal those of a scan with the stage not wired.

987. **A partly read member list says so (M-4).** "Not every member read", and an outside count from it reads "At least …".

988. **One link to Home for the reviews (M-5).** "See the reviews on Home" links `/home`, where every open review is, rather than one of
them chosen by map order.

989. **V52 stays V52 on this branch (M-10, declined here).** The number is the coordinator's to assign at merge, as for every wave-2
branch; renumbering now could collide with a sibling's choice. Costs if wrong: none if renumbered at merge; Flyway refuses an
out-of-order V51 otherwise, loudly, before any change.

990. **A review whose part this scan could not read says so (N-7).** When a groups kind is unavailable and this scan made no candidate
for it (refused, failed, not granted), its open review ends "This scan could not check these groups again."

991. **The exact member-page cap on the last group is no stop (N-1)**, the stacked KDoc is separated (N-2), one group reads "Radar looked
at your one group." (N-3), the E2E doc's return address and switch list are corrected (N-4), the privacy policy says "A build-time test
checks that our code only reads groups" (N-5), and `ScanStarter`'s log lines say "read grant" (N-6).

992. **The ArchitectureTest groups rule stays a literal-path rule (N-8, declined).** A URL assembled from pieces would pass it, but the
rule that no file outside `google/write/` holds a mutating verb beside a Google host, and the write package's pinned three endpoints,
stand behind it. Closing it fully needs a call-graph check, out of scope for a read feature.

993. **Counts come only from groups this scan read (fix wave, found on the harness).** A finding that carries groups not read again has
no outside-member, join or view count of its own; the review then names the groups without a count, rather than "0 outside members".
And a review whose part this scan could not read says only "This scan could not check these groups again.", never the previous scan's
"could not check 1 of them again on this scan".

## Re-review fixes (2026-11-21)

994. **Carry-over is bounded (R-1).** A group a finding carries drops out of it, with a plain line in the review, when (a) this scan's
group list ended and no longer has it ("1 group named before no longer exists in Google and is left out."): the stage compares the open
groups findings' names with every listed address, in memory, and keeps only the absent names on the scan row (`absent_groups`, at most
500, organisation data); or (b) it has gone unread for more than 4 scans in a row (`carriedScans` per group, "1 group Radar could not
check for several scans in a row is left out."). A cut list never says a group is gone. Why: a deleted or renamed group would otherwise be
carried for ever in a domain whose read is never complete. V52 is edited in place: it is unreleased. Costs if wrong: a group unread for a
month and still open drops out until a scan reads it again, when it is raised afresh.

995. **"Anyone can join" with `allowExternalMembers` unreadable is settings not read (R-2).** Both values decide the join leg (ruling
981), so without the second the group is neither open nor closed: its settings are unread, the row says so, and it cannot drop out of or
resolve `GROUP_OPEN_TO_INTERNET`.

996. **A mixed finding says whose count it is (R-3).** When some named groups were carried, the outside-member count reads "in the groups
Radar read this scan", never "in all".

997. **One call's retries may wait up to 15 s (R-4).** At 5 s a 429 asking for a longer wait ended the part at once; 15 s honours a usual
`Retry-After` while one bad group still cannot spend the 120 s read.

998. **Up to 500 names are carried (R-5).** Past it, the oldest carried names drop out and are counted with the "left out" line, never
forgotten silently.

999. **One group is "its", never "their" (R-6).** "Radar looked at your one group. It read none of its settings."

## Wave 2 final review fixes (2026-11-22, master 2918125e, branch `wave2-fixes-2026-11`)

Numbers 1000 to 1149 belong to the mobile devices and data transfer files; this file continues at 1150.

1150. **A groups grant after Google refused any part of the latest groups read starts a scan though no scope is new (final review
M-3, ruling 933 carried over).** "Refused" is `PERMISSION_DENIED` on the list, the settings or the members part of the latest finished
scan (`GroupsAuditRepository.latestReadDenied`). Today Security offers the grant only while a scope is missing, so this matters only
for a grant reached another way, but the rule is the same for every read grant. Costs if wrong: one extra scan.
1151. **The groups rollback clears a pending `GROUPS_READ` grant mark (final review M-4),** statement 3 of
`rollback-groups-audit.sql`, for the reason of alert ruling 937. Costs if wrong: an admin starts an unfinished grant again.
