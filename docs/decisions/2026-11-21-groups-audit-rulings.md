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
