# Agent step 3: a briefing that turns up, approvals from the email, replies by email

**Date:** 2026-11-07. **Status:** designed, not built. **Builds on:** the
[agent spec](2026-10-28-workspace-agent-design.md) (steps 1–2 built and live since 2026-10-31) and
the [Town study](../../../reports/Town%20AI%20agent%20study.md), ranks 1–4. Where this spec and the
agent spec's §3.1, §3.4, §3.5 and §11 disagree, this one wins, and §8 below lists what changes there.

Two build parts, each its own implementation plan, flag and deploy:

| Part | What | Needs | Flag |
|---|---|---|---|
| **3a** | §1 briefing on at upgrade, "what I did", a quiet week; §2 approve from the email by a confirm page; §3 "your domain as I see it" on Home; §7 docs put right | nothing outside the code | none new: under `AGENT_ENABLED` / `AGENT_ACTIONS_ENABLED` |
| **3b** | §4–§6 replies by email, parsed by code | SES receiving, an S3 bucket, IAM rights (§6.1) | `AGENT_INBOUND_ENABLED` |

**No model is used anywhere in step 3.** The Town study proposed the model as a fallback sorter for
replies. Its only output that changes anything would be QUESTION, and questions are answered by
step 4's conversation; until then every reply the grammar does not understand gets the same
deterministic answer. So the model adds cost and a prompt-injection surface and buys nothing yet.
It arrives with step 4, behind Bedrock zero data retention, as already planned.

What Town showed that this spec takes: the briefing comes with the account, it closes the loop on
what the agent did, a quiet week is one line, the email carries the decision, the agent shows the
user what it thinks it knows and asks to be corrected, and you can reply to it. What it
deliberately does not take: any automatic action, "switch to auto", or the offer to stop asking
(Rule 8; study §"Town's trust ramp").

---

## 1. The weekly briefing turns up, says what Radar did, and keeps a quiet week short

### 1.1 On at upgrade

Ruling 16 planned it; it was never built. The weekly briefing is switched on when a domain first
becomes paid **by a subscription**, addressed to the admin who paid:

- **Where:** in the checkout sync (`POST /billing/checkout/{sessionId}/sync`), the one moment a
  signed-in admin is known to have just paid. When the sync stores a paid subscription, and the
  tenant has **no `WEEKLY_BRIEFING` row at all** (never switched on, never switched off), it calls
  `RoutineSwitch.set(tenant, WEEKLY_BRIEFING, true, sessionEmail)` with a new `set_via = UPGRADE`.
- **Fallback:** a lost return (tab closed at Stripe) is caught on the next `GET /agent/home` by the
  connected admin, under the same conditions.
- **Never:** when billing is off (`Entitlement.EVERYONE` makes everyone "paid"), for a
  complimentary tenant, or for a tenant whose admin switched it off before. An explicit off always
  wins over this default.
- **Said once:** Home shows a dismissible line, "Your weekly briefing is on: Mondays from 07:00 to
  {email}. Turn it off in Settings.", and the first such email's "why you're getting this" line says
  it came on with the subscription.

Rule 4 holds: no email is asked for, the address is the OAuth one, paying is an explicit act, and
every email carries one-click unsubscribe.

### 1.2 "What I did": a new part, before what changed

A new `BriefingPart.DONE`, between NUMBER and CHANGES, written by code only (not in `MODEL_PARTS`,
like PROPOSE). Facts (`BriefingDone`, counts and figures only, no ids, so `BriefingPrivacyTest`
still holds): actions finished since the previous weekly briefing's scan, or 7 days for the first:

- releases `DONE`: count, monthly sum in the figure's own currency, the earliest undo deadline still
  open;
- undos `DONE`: count;
- `FAILED`, `UNKNOWN_OUTCOME`, `SKIPPED_CHANGED`: one count, "did not go through".

Wording, for example: "Since 3 November I released 3 licences you approved (41.60 EUR a month).
You can undo each in the app until 21 November. 1 approved release did not go through; Activity
says why."

CHANGES' "licences released" then counts only seats released **outside** Radar (seats whose
release Radar did in the same window are subtracted), so nothing is said twice.

### 1.3 A quiet week is one line

Town's rule is "on a genuinely quiet day, say so in a line", and never repeat. Radar's briefing
today repeats NUMBER and PROPOSE every Monday whether or not anything moved. A weekly briefing is
**quiet** when, since the previous weekly briefing: CHANGES is empty, DONE is empty, no proposal
was created, and renewal is not within 30 days. A quiet briefing is still sent (the admin learns the
agent ran), in a short form:

- subject and headline: "A quiet week on {domain}";
- one line: "Nothing changed since {previous date}." plus, if proposals wait, "{N} proposals worth
  {X} a month are still waiting in the app." (the link to Home);
- the scan line, the coverage note on a partial scan (Rule 9: never "all clear" on a partial
  scan), the footer.

The first weekly briefing after upgrade and the sample are never quiet. The renewal countdown and
CHANGES are unaffected.

---

## 2. Approve from the email, through a page a scanner cannot trigger

### 2.1 What the email carries

Only when the tenant's **names in email** is on (agent spec §3.7, unchanged) and actions are on:

- each approvable proposal line (`RELEASE_LICENCE` today; `SUSPEND_USER` stays off with ruling 91)
  links to its own **confirm page**, `/agent/a?t={token}`, instead of `/p/{id}`;
- under the list, one batch line when two or more approvable proposals are open: "Approve all
  {N} releases ({X} a month)", linking to a batch confirm page. The batch covers **every** open
  release proposal at the moment the email is queued, frozen on the message
  (`agent_message.batch_proposal_ids`), capped at 50 (the executor's daily limit);
- proposal lines are numbered `1.`… so a reply can name them (§5).

With names off, nothing changes except one sentence under the proposals when one is approvable:
"To approve straight from this email, turn on names in email in Settings." `REVIEW` lines keep
their Admin-console links in both modes.

### 2.2 The token

`AgentTokens` gains a second purpose: `base64url(payload).base64url(HMAC-SHA256(key,
"agent-link|" + payload))`, payload = `tenantId|messageId|target|expiresEpochSec`, where `target`
is a proposal id or `BATCH`. Same `AGENT_LINK_KEY`; the purpose string keeps it from ever verifying
as an unsubscribe token and the reverse. Expiry: the message's send time + 14 days. The recipient
is not in the token; it is the message row's, read on use.

### 2.3 The page

A signed-out page at `/agent/a?t={token}`, rendered by the server like the unsubscribe page
(`AgentUnsubscribeController`: no session, no SPA, light and dark by the system setting); its
button is a same-origin form POST, which `SameOriginWriteFilter` already allows:

- `GET ?t=` **only reads.** It returns the proposal(s): seat address, SKU, figure and when it is
  realisable under the declared plan, days inactive with the last activity date, the proposal's
  state, and, once approved, its action's outcome. Mail scanners (Safe Links, Mimecast) fetch
  links before people click; a GET changes nothing.
- `POST {t, decision: APPROVE | DECLINE}` is the click. APPROVE calls `approve` /
  `approveAll` with `by = message.recipient` and `channel = SIGNED_LINK`; DECLINE calls `decide`
  with no reason (batch pages offer approve only). Every existing gate applies unchanged: paid,
  actions on, still `PROPOSED`, not expired, and `replaced(tenant, by)`, so a link sent to an address
  that is no longer the connected admin is refused with "This link was sent to {address}, who is no
  longer the connected admin. Sign in to decide."
- The page is refused, without detail, for a bad signature, an expired token, a message whose
  tenant has names in email off now, or a proposal not in that message. Each refusal links to the
  app.
- After APPROVE the page says "Approved. I'm releasing it now; you can undo it in the app for 14
  days." and reloads the `GET` page after a few seconds (`<meta http-equiv="refresh">`, no
  script), which then shows the action's outcome.
- The batch page lists every seat with its figure and the total, and runs once over that list.
  It changes no setting (ruling 75), and reports per seat what was approved and what was refused
  and why.

### 2.4 Message-ID: replaced by a reply token

The study said to send the stored `Message-ID` now. **Amazon SES overwrites any `Message-ID` we set**
([SendRawEmail](https://docs.aws.amazon.com/ses/latest/APIReference/API_SendRawEmail.html)).
The id the recipient actually sees is `<{SES MessageId}@eu-west-1.amazonses.com>`, built from the
`provider_message_id` the sender already stores. 3a stores that as `agent_message.sent_message_id`
so 3b can use it as a second check; 3b's primary match is the reply token (§4.2), which does not
depend on headers that mail clients may drop. The unused `message_id` column stays until a later
release drops it.

---

## 3. "Your domain as I see it" on Home

Town's first a-ha is "here is who I think you are; correct anything that's off". Radar's is a card
on Home, **under** the free number, never in front of it (Rule 4), shown until the admin answers or
dismisses it, for every tenant with the agent on (free or paid: plan, renewal and ignore rules are
already free settings).

**What it shows** (one new read, `GET /agent/profile`, all from the latest finished scan and the
tenant row):

- licensed seats by SKU name, with the count;
- how many seats the scan could judge, and how many it could not, with the reason;
- the number of admins, and "only one super admin" when that finding is open;
- the plan as Radar assumes it ("I'm assuming annual, which is the lower figure, so I never
  overstate a saving" for `UNKNOWN`);
- the renewal date, or "I don't know when you renew".

**Three closed questions**, each saved on its own as it is answered, through the existing
endpoints:

1. "Which plan are you on?" Flexible / Annual commitment / I don't know → `plan_type`.
2. Shown when the answer is Annual: "When does it renew?" → `renewal_date`.
3. When idle seats exist: "Should I leave any of these alone? Shared mailboxes and archive accounts
   often look idle." Up to 10 idle seats, biggest figure first, each with a tick → an `IGNORE_SEAT`
   preference with the reason "Leave alone (told on Home)", visible and deletable in "What I've
   been told".

Answering or "Not now" sets `tenant.profile_answered_at`; the card does not return. Every answer
can be changed later in Settings, where these fields already live.

---

## 4. Replies by email (3b): receiving

### 4.1 Where replies go

Every agent email gains `Reply-To: radar+{replyToken}@reply.workspaceradar.com` while
`AGENT_INBOUND_ENABLED` is on. A subdomain, because `workspaceradar.com`'s own MX stays with Google
Workspace (the contact mailbox). SES receives for `reply.workspaceradar.com` in `eu-west-1`, scans
for spam and viruses, and writes each mail to an S3 bucket (SSE-S3, 7-day lifecycle).
`InboundMailPoller` reads the bucket every minute (batch 20, delete after processing,
at-least-once, idempotent on the S3 key).

### 4.2 The reply token

`{messageIdHex}{mac16}`: the message's UUID as 32 lowercase hex characters and the first 16 hex of
`HMAC(key, "agent-reply|" + messageId)`. 48 characters, lowercase-safe, fits a 64-character local
part. It names the message and cannot be guessed; forwarding the email does not carry it to anyone's
"reply" button except the original recipient's.

### 4.3 What is accepted

A mail is processed only if all hold; otherwise it is deleted, counted, and **never answered**
(so nothing can make Radar mail a stranger):

1. a recipient address is ours and its token verifies, naming a message of ours;
2. it is not automatic: no `Auto-Submitted` other than `no`, no `Precedence: bulk|junk|list|auto_reply`,
   not from `mailer-daemon` or `postmaster`, no `X-Autoreply`/`X-Autorespond`; SES spam and virus
   verdicts not `FAIL`;
3. the `From` address equals that message's `recipient` (case-insensitive);
4. the message was sent no more than 14 days ago;
5. that tenant has had fewer than 20 replies processed today.

**Sender authenticity.** Rule 3 above is necessary, not sufficient: `From` can be forged. A command
runs only if SES's `Authentication-Results` shows the `From` domain authenticated with alignment:
`dmarc=pass`, or `dkim=pass` with `header.d` equal to (or a parent of) the `From` domain, or
`spf=pass` with the `smtp.mailfrom` domain equal to it. This is DMARC's own alignment test, done
by us so it also works for the many small Workspace domains that publish no DMARC record: Google
sends with the user's own address as envelope sender, so SPF aligns even without custom DKIM. A
mail that passes 1–5 but fails this gets an answer (to the stored recipient, never to `From`):
"I couldn't confirm that reply came from you, so I did nothing. You can decide in the app." The
exact header format is confirmed on the first live test (§6.2) before the flag goes on.

**Radar only ever writes to the stored recipient.** Every answer goes to `message.recipient`,
threaded with `In-Reply-To` set to the reply's own `Message-ID`, never to an address taken from the
incoming mail.

### 4.4 The text

The `text/plain` part (else the HTML part as text), the quoted original stripped: everything from
the first line that is a quote marker (`>`), an attribution (`On … wrote:`, `Am … schrieb …:`), an
`-----Original Message-----` line, or an Outlook header block (`From:` followed by `Sent:`). The
first 4,000 characters are kept; the command is read from the first non-empty line.

---

## 5. Replies by email (3b): the grammar, and what it does

### 5.1 The grammar, parsed by code

Case-insensitive, on the first non-empty line, the whole line must match. Numbers are the proposal
numbers printed in that email (§2.1).

| Reply | Means |
|---|---|
| `yes 1 3`, `approve 1, 3`, `yes 2` | approve those |
| `yes` / `approve` alone | approve, **only** if the email listed exactly one approvable proposal |
| `yes all` / `approve all` | approve the email's batch (§2.1) |
| `no 2`, `decline 2` | decline those, no reason |
| `snooze 1`, `snooze 1 3 14 days`, `snooze all 2 weeks` | snooze for that long (default 7 days, at most 90) |
| `stop` / `unsubscribe` | every routine off for this recipient, as the unsubscribe link does |

Anything else is **not understood**, including a `yes` with anything more on the line ("yes but not
2", "yes, after Friday"). Town's lesson from alfred_: a yes with a change is a change, not a
yes. Numbers not in the email, or a bare `yes` over several proposals, are not understood either.

### 5.2 What happens

- **Approve.** Only when names in email is on and actions are on (agent spec §3.7: nobody approves a
  seat they cannot see). Each number is judged on its own through `approveAll(tenant, ids, by =
  recipient, channel = EMAIL_REPLY)`, with every existing gate. With names off: "To approve by
  reply, turn on names in email in Settings. Nothing was changed." plus the app link.
- **Decline / snooze:** in both modes, through `decide`, with `channel = EMAIL_REPLY`.
- **Stop:** the unsubscribe path.
- **Not understood:** "I only understand short replies such as `yes 1 3`, `no 2`, `snooze 1` or
  `stop`. Nothing was changed. You can decide in the app.", with the numbered lines repeated. When
  step 4 ships, this becomes the hand-off to the conversation.

Every processed reply gets exactly one answer, which says what was understood and, per proposal, what
was done or why not: "You replied `yes 1 3`. Approved: 1. alice@… (Business Standard, 14.40 EUR a
month), 3. bob@… (…). I'm releasing them now; each can be undone in the app for 14 days. Next
Monday's briefing will say how it went." Names appear in the answer only under the same rule as in
the briefing.

### 5.3 Kept

`agent_reply`: tenant, message, received at, the S3 key, the sender, the authentication verdict,
the kept text (≤ 4,000 characters), the parsed command, the outcome per proposal, the answer's
message id. Kept 30 days, then deleted. The raw mail lives only in S3, 7 days. Activity lists
replies beside messages and actions.

---

## 6. Replies by email (3b): outside the code

### 6.1 Owner steps (AWS and DNS)

A script, `infra/lightsail/turn-on-replies.sh`, in the style of `turn-on-agent.sh`, does the AWS
part and prints the DNS records:

- an MX record `reply.workspaceradar.com → inbound-smtp.eu-west-1.amazonaws.com` (priority 10);
- an SES receipt rule set, active, with one rule for `reply.workspaceradar.com`: spam and virus
  scanning on, action S3 to `workspaceradar-agent-inbound` (SSE-S3, block public access, a 7-day
  lifecycle rule, a bucket policy letting only SES put objects);
- the agent's IAM user gains `s3:ListBucket`, `s3:GetObject` and `s3:DeleteObject` on that
  bucket and nothing else.

**Spend:** SES receiving is USD 0.10 per 1,000 mails, plus S3 pennies. At Radar's volume it rounds
to zero, but it is a new running cost, so it is listed here for the owner.

### 6.2 Gate before `AGENT_INBOUND_ENABLED` goes on

1. A real reply from the owner's Workspace mailbox to a briefing on the owner's tenant, processed
   end to end (`yes 1` on a test seat, then its undo in the app), with the stored
   `Authentication-Results` read and the alignment test confirmed against it.
2. A forged reply (wrong `From`, then right `From` from another server) shown to do nothing.
3. **Legal pages (owner decision):** the privacy policy, DPA and `docs/DATA-INVENTORY.md` gain
   "replies to the agent's emails: the text and sender, kept 30 days; the raw mail, 7 days, in S3
   in eu-west-1". No new sub-processor (AWS already is one). Drafted with 3b, shipped only when
   the owner agrees.

---

## 7. Docs put right (in 3a)

The study found ten places where the docs and the code disagree. 3a fixes the docs, since the code
is what runs. The agent spec's header (it says nothing is built); its renewal days (90/30/16, as
`RoutineClock`); its sender (`radar@`); its preference kinds (the three that exist, the rest
marked "not built"); its "on for paid tenants" (now §1.1); STATUS and FEATURES gain the renewal
countdown; CLAUDE.md §1's "or suspends the user" and "Bedrock may reword" get "(off in
production)"; the agent spec's V26 reply table becomes this spec's migration. The decline dialog's
"It helps me propose better next time" is cut to what is true ("I'll keep it with the decision")
until rank 5 of the study makes it true.

---

## 8. Data

Expand-only, numbered from the next free version at build time:

- **3a:** `agent_routine.set_via` (`APP`, `UPGRADE`); `agent_message.batch_proposal_ids uuid[]`,
  `agent_message.sent_message_id text`; `tenant.profile_answered_at timestamptz`.
- **3b:** `agent_reply` (tenant-scoped, V9 composite-FK rule, indexed `tenant_id`, 30-day
  retention in the existing pruner).

Configuration, 3b: `AGENT_INBOUND_ENABLED` (default false), `AGENT_REPLY_DOMAIN`,
`AGENT_INBOUND_BUCKET`. Startup refuses inbound on without actions' settings, the bucket, or the
domain, as `digest` does today.

---

## 9. Testing

- **Pure and table-tested:** the quiet test, the DONE facts and wording (and the CHANGES
  subtraction), the token formats (tamper, expiry, wrong purpose, replay), the reply grammar (every
  row of §5.1 and its near misses), quote stripping, the auto-reply filter, the alignment test
  against recorded `Authentication-Results` headers.
- **Integration:** the link endpoints (GET never changes state; POST refused on every gate), the
  upgrade auto-enable (on once; never after an explicit off; never with billing off), the poller on
  recorded raw mails (plain, HTML, quoted, Outlook, forwarded, wrong sender, unaligned, foreign
  token, auto-reply) to an outcome and an answer.
- **Frontend:** the confirm page's states, the profile card, the Home notice.
- **End to end** (owner's rule, `scripts/e2e-server.sh`, [docs/E2E.md](../../E2E.md)): 3a's link
  flow and profile card on the local stack before its deploy; 3b with a raw mail dropped into a local
  bucket stand-in, and then §6.2 live. What stayed stubbed is said in each hand-off.
- Both 80% coverage gates stay.

---

## 10. Out of scope

Any model use (step 4, which must first add a URL/link check to `BriefingValidator` and
`TextChecks`: the study found neither has one, and a model-written link was the leak in EchoLeak
and the Superhuman case); answering questions by email (step 4); closed decline reasons and the
evidence export (study ranks 5–6); German replies; replies from anyone but the recipient; changing
the recipient by reply; any automatic action or standing approval.
