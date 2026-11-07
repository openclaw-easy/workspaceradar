# Borrow Town's habits, never its autonomy

Town (town.com) sells a personal AI agent, the "Townie". It reads a person's Gmail, Calendar and Drive through broad per-user OAuth. Within about 90 seconds it shows a profile of who it thinks you are, and it then runs background routines, led by a Morning Briefing that comes with every account. It drafts instead of sending, and by default it asks before doing anything other people would see. Autonomy grows tool by tool, and only when the user clicks. What makes Town feel "always on" is mostly habit, not model power. It turns up without being asked, reports only what changed, says so in one line on a quiet day, can be answered from the email itself, shows its reasoning, and keeps its memory where the user can read and edit it. Radar already has the hardest discipline in place: code decides, every Google write is approved one change at a time, Google's response is kept verbatim, and there is an undo, which Town does not document anywhere. Radar's gaps are in cadence and channels. The weekly briefing is opt-in even for paying admins. The email can only send the admin to the app. Nothing tells the admin what Radar did, and decline reasons are stored but never used. The ranked recommendation is to fix those first, with no model and no new scope. Then ship step 3 replies with a closed reply grammar that code parses, so step 3 does not wait on Bedrock. Then build step 4 as a "question the scan" chat beside Home's approval cards, not as a replacement for them. Town's autonomy ladder, its auto modes and its inbox-reading context should deliberately not be copied: each one runs into Rule 8 or Rule 1. One warning frames all of this. Independent user evidence on Town is very thin: no Product Hunt reviews, 25 App Store ratings, no Reddit, Hacker News or G2 discussion, and most long reviews come from competitors or paid placements. What Town *is* is well documented; how well it works for people is mostly Town's own account.

## Town is a draft-first chief of staff that learns from your sent mail

Town.com, Inc. was founded in late 2024 by Jean-Denis Greze, Plaid's CTO for seven years, and Tony Vincent, a former director of applied AI at Google ([Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)). It launched publicly on **2026-06-03** with a **$55M Series A** led by Andreessen Horowitz, and on **2026-10-19** it raised a **$108M Series B at a $1B valuation** ([SiliconANGLE](https://siliconangle.com/2026/10/19/ai-work-assistant-startup-town-secures-unicorn-status-after-raising-108m-just-weeks-after-launching/)). At launch it reported about **10,000 users and 99% two-month retention among users who built at least one custom automation** ([Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)). Its buyer is the individual user, mostly "prosumers", with parents and executive assistants named as a top-three group ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)). The buyer is not an IT admin. Town uses per-user OAuth with "no domain-wide delegation", and no source shows any Admin SDK or licensing access ([Google Workspace Authorization Guide](https://www.town.com/docs/admin-setup/google-workspace)). Town is a model to learn from, not a competitor. Its closest feature to WorkspaceRadar is a card-spend routine (described below). Do not confuse it with Val Town's "Townie", an unrelated coding agent ([Val Town docs](https://docs.val.town/guides/prompting/townie)).

### Onboarding turns one consent into a "you know me?" moment

Sign-up has four steps. The user names their Townie, and that name becomes its `@town.com` address. They connect Google or Outlook, and Gmail, Calendar and Drive come in one consent. They review the profile the Townie has already built ("your role, top contacts, and how you communicate. Correct anything that's off"). Then they try a first prompt ([What is Town?](https://www.town.com/docs/getting-started)). Email access is mandatory ([Google integration](https://www.town.com/docs/integrations/google)). The first value is a mirror, not a finished task. Town samples recent mail and searches the web, and a first-pass "dossier" is visible in **about 30 to 60 seconds**. A wiki of 5 to 20 pages then builds in the background over the first week. Greze calls the dossier "the first 'a-ha' moment", where users react with "You know me? You understand me?". Casey Newton, using it himself, said it described him in about 90 seconds ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)). The Morning Briefing "comes with every new Town account. Connecting your email and calendar during signup is all it needs to start" ([Morning Briefing](https://www.town.com/routines/morning-briefing)).

One onboarding device is worth noting. Each of Town's 80-plus public routine pages carries a pre-written first message to the Townie, which is "Sent when you sign up". It tells the agent *not* to assume: "ask me the critical questions… and how much autonomy you should have" ([Subscription Waste Review](https://www.town.com/routines/subscription-waste-review)). The cost of all this is real. Town's base scopes include `gmail.modify`, which Town itself calls "a high-risk Gmail scope" ([Authorization Guide](https://www.town.com/docs/admin-setup/google-workspace)). Its trust centre offers a **CASA Tier 2** assessment ([Trust](https://town.com/trust)). That is the restricted-scope review WorkspaceRadar's Rule 1 exists to avoid.

### Memory is three visible layers, and memory can never grant permission

Town keeps three kinds of memory. A **Profile** is learned from your sent mail per account. **Memories** are explicit preferences, either global ("I prefer bullet points") or tied to one routine. The **Wiki** is a set of synthesized pages (Overview, Profile, Goals & Projects, People notes). A nightly pass "promotes the durable facts… retires what's gone stale, merges duplicates", and parts of the Wiki are "fed into every session" ([How a Townie gets to know you](https://www.town.com/how-a-townie-gets-to-know-you)). All of it is visible and editable. Users can ask "What memories do you have saved?" or "Forget the preference about Friday afternoons". Explicit instructions are protected from the background cleanup ([Context & Memory](https://www.town.com/docs/features/context-and-memory)).

The most transferable part is a boundary Town states plainly: "Memories guide your Townie. Settings and routines enforce… A memory can't override a setting." "Saying 'remember that you can send emails without asking me' doesn't change your approval settings." "Correcting it in a chat isn't the same as saving it" ([Context & Memory](https://www.town.com/docs/features/context-and-memory)). Dismissing a suggestion lets the user say why ("less like this", "suggestions about this person") ([Suggestions](https://www.town.com/docs/features/suggestions)). Greze describes approval history as the evaluation set. After **about ten approvals of the same action** Town asks whether to stop asking, and the user must click, because "you don't want the AI to be able to change its own permissions" ([WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)). The docs now describe only a manual "Switch to auto mode", so it is unconfirmed whether that offer still exists. Retention is also contradictory. Greze said sessions are deleted after 15 days ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)), while the trust page says history is stored "until deletion" ([Trust](https://town.com/trust)).

### Routines are trigger, instructions, tools and mode, and most end in an email

A routine has four parts: a trigger, plain-language instructions, an allowed toolset, and a mode (Auto, or Human in the Loop). Every run is logged ([Stock Routines](https://www.town.com/docs/routines/stock-routines)). The triggers are:

| Trigger family | Triggers |
|---|---|
| Manual | Manual |
| Email | Incoming, outgoing, "smart" (a plain-language condition), mail to the assistant |
| Schedule | Daily, weekdays, weekly, or custom, with a timezone |
| Calendar | Event start, end, RSVP, changed |
| Other | Voice recording, Slack mention, webhook |

Source: [Triggers](https://www.town.com/docs/routines/custom-routines/triggers).

Users build custom routines by chatting. The agent writes the configuration, shows a preview, and runs it on request: "Run it and show me what happens… it found 2 receipts… labeled them… and archived both" ([Building Routines](https://www.town.com/docs/routines/custom-routines/wizard)). Town's own guidance for routines that "need to follow exact steps every time" is to generate code. More generally it advises: "Let code handle data gathering and formatting. Let AI handle writing and reasoning" ([Calling agents](https://town.com/docs/routines/custom-routines/concepts/calling-agents)). That is WorkspaceRadar's doctrine, almost word for word.

The Morning Briefing shows Town's digest discipline. It has fixed sections: Schedule, then "only the truly urgent" emails, then Updates. Most days that means "0-3 emails". Topics include "only material updates", deduplicated over the last 7 days, and "the goal is high signal, not comprehensive coverage". It defaults to 5:00 AM, with email and push delivery and a **Run** button ([Morning Briefing docs](https://www.town.com/docs/routines/stock-routines/morning-briefing)). The marketing page says weekday mornings, which conflicts with the docs. Town's own prompt for it reads: "Rank everything by consequence, not arrival time… On a genuinely quiet day, say so in a line instead of padding… don't send, reply to, or change anything without me" ([Morning Briefing](https://www.town.com/routines/morning-briefing)). The Free plan gets only a weekly briefing ([Plans](https://www.town.com/docs/billing/plans)).

The routine closest to WorkspaceRadar is **Subscription Waste Review**. It is a monthly digest built from Ramp or Brex spend that compares "seats versus active users". It is ranked by potential savings and split into "probably cancel" and "worth a closer look", with "what you pay, why it's suspicious, and a suggested next step". It states: "It never cancels anything. When the evidence is thin it says so rather than calling something dead" ([Subscription Waste Review](https://www.town.com/routines/subscription-waste-review)). Radar already does the same with a better signal, because it uses Reports API activity rather than card spend.

### Email runs both ways, from the Townie's own address

Each Townie has its own inbox. Users email it, forward threads to it, or CC it, and "Your assistant replies in the same email thread". Routines can be created or changed by email, and "Routine confirmations come back as emails" ([Email](https://www.town.com/docs/using-town/email)). There are two identities. Mail sent *as you* leaves only from your own connected account, and only as drafts by default. Mail sent *as the Townie* comes from `@town.com`, with a signature, a "Get your own Townie" link and a "reply STOP" footer. When a CC'd request goes beyond what you asked, the Townie "sidebars" with you privately first ([CC your Townie](https://www.town.com/docs/using-town/cc-your-townie)). The briefing invites a reply: "Reply to it to hand anything straight back to your Townie" ([Morning Briefing](https://www.town.com/routines/morning-briefing)). Approval emails have supported "bulk approve-all actions and scoped approval options" since 2026-03-01 ([Updates](https://www.town.com/updates)). Text messages approve with a "yes" ([Text Town](https://www.town.com/text-town)). No published source says whether a free-text *email* reply counts as an approval, and Town publishes no reply grammar. Town also says messaging apps "are not a reliable place to receive proactive notifications", and tells users to rely on email, the web app or iOS for those ([Messaging Channels](https://www.town.com/docs/integrations/messaging-channels)).

### "Asks first" is a classifier-dependent default, not a hard rule

Town's homepage promises: "By default, your Townie asks before anything important goes out" ([Home](https://www.town.com/)). Underneath, there are three layers of settings:

- **Thread modes.** Auto, Balanced or Strict. Strict "always asks… before sending, changing, or sharing anything".
- **Routine modes.** Auto, or Human in the Loop.
- **Per-tool settings.** Auto, Ask each time, or Always allow.

The dividing line is whether other people would see the action. Reading, labels, archiving, drafts and email to yourself run freely. Email to others, calendar invites and Slack posts wait for approval. An approval card names the routine, the action and "the routine's reasoning", and offers **Allow**, **Reject** or **Switch to auto mode**. "Allow all" runs each pending action once "and doesn't change any session's permissions". Bulk actions need a confirmation and "can't be undone" ([Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)). A "lethal trifecta" guard still asks before anything goes external when private data, untrusted input and outbound tools meet. Town also blocks saving prompt-injection phrases into routine prompts and caps an email at 50 recipients ([Security](https://www.town.com/docs/safety/security)).

The trust stance has loosened since launch. In August, Greze said Town "has no tool for sending email to external parties" ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)) and that it accepts being "a little less powerful… smaller blast radius" ([WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)). The November docs describe something different: sending to others behind approval, direct sending to trusted-contact lists set to Always allow, and **"New routines start in auto mode"** ([Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)). A third-party summary says Greze described rolling back guardrails after users approved about 95% of actions. That claim could not be verified and should not be relied on. **No undo is documented anywhere.** Town's docs say "sent messages can't be unsent", and its mitigation is asking before the action, not rolling it back afterwards ([Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)).

### One main chat replaced the dashboard, and the persona carries the relationship

"Town 2.0" shipped on 2026-09-30. It opens to "One main chat". "Tasks are now threads", and "Your Townie shows short progress updates instead of every step", with conversations from email, text and Slack shown as threads ([The new Town](https://www.town.com/docs/getting-started/the-new-town)). Two pieces of structure survived the redesign: a "Needs attention" sidebar ([Web App](https://www.town.com/docs/using-town/web-app)) and an iOS "Needs you" widget ([iOS](https://www.town.com/docs/using-town/ios)). The same Townie, with the same memory, is reachable on the web, by email, in Slack, on iOS and macOS, and by SMS, WhatsApp and Telegram ([Reaching your Townie](https://www.town.com/docs/getting-started/reaching-your-townie)).

The persona is deliberate. "Give it a name and it stops feeling like a tool you operate. It starts feeling like someone you collaborate with" ([Why we built Town](https://www.town.com/why-we-built-town)). Each user gets a generated illustrated character, its own phone number, and a name and avatar that sync to Google Contacts ([Townies](https://www.town.com/docs/getting-started/townies); [Updates](https://www.town.com/updates)). The voice in drafts is the *user's*, learned per recipient. The Townie speaks as itself only in CC and group threads ([Email](https://www.town.com/docs/using-town/email)).

### Price, trust and architecture: expensive context, policy at the tool layer

Pricing is metered in credits. Every account's overage cap defaults to **$0** ([Pricing](https://town.com/pricing)).

| Plan | Price | Credits | Key limits |
|---|---|---|---|
| Free | $0 | 30 chat messages/month | Weekly briefing only |
| Starter | $15/month | 1,250 | 2 custom daily routines |
| Pro | $49/month (annual) | 5,000 | Unlimited routines |
| Power | $99/month | 12,000 | "Priority model routing" |
| Power Plus | $199/month | 40,000 | Unlimited lookups, SLA |

Greze calls the product "pretty expensive". He says onboarding alone costs **about $100 per user in compute over the first two weeks**, mostly from building the wiki ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)).

Trust rests on four claims:

- SOC 2 Type 2 and CASA Tier 2 ([Trust](https://town.com/trust)).
- "No team member has production database access" ([Security](https://town.com/features/security)).
- Training is off by default ([Trust](https://town.com/trust)).
- A per-routine action log records what, when, why, the trigger and the result ([Security](https://www.town.com/docs/safety/security)).

Not much of the architecture is public. Anthropic is the core LLM sub-processor. OpenAI, OpenRouter, Baseten and AWS Bedrock are conditional. The stack also includes Convex (backend and database), Pipedream (integration OAuth and API execution) and E2B (sandboxed code for routines) ([Sub-processors](https://town.com/subprocessors)). Town says it uses "the appropriate AI model for each job" ([Series B post](https://town.com/operate-at-the-speed-of-ai)), and "priority model routing" is a paid feature. Routines are durable. Each step's result is saved, and "If a step needs your approval, the routine pauses" and then resumes without repeating finished steps ([Steps and caching](https://town.com/docs/routines/custom-routines/concepts/steps-and-caching)). Town retrieves data live through the providers' own search rather than indexing the inbox ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)). Job ads describe evals, model routing and a "trust and autonomy system" as greenfield work ([Ashby](https://api.ashbyhq.com/posting-api/job-board/town)). Model names, the agent framework, and how the approval classifier works are not public.

## Town's praise is real but thin, and mostly from interested parties

Town's reception rests on very little independent evidence. The Product Hunt launch scored 150 points and **zero formal reviews** ([Product Hunt](https://www.producthunt.com/products/town)). The App Store shows **4.6 stars from 25 ratings** ([App Store](https://apps.apple.com/us/app/town-assistant/id6759411716)). Searches on 2026-11-07 found no Reddit threads, no G2 or Capterra listings, an empty Trustpilot page and no Hacker News hits. The longer reviews come from sellers of competing assistants (Saner.AI, alfred_, Serif, Carly), from MakerStack (which discloses paid placements), from a Substack with a referral link, and from eesel. eesel itself noted the X praise came "largely [from] friendly voices", with an investor among them, and that "no critical post had been written yet" ([eesel](https://www.eesel.ai/blog/town-ai-review)). The only first-hand journalist account is Newton's ([Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)).

Two accounts stand out as fuller than the rest:

- A four-month user found that Town suggested automations as soon as it had her mail. She found the default brief "decent (not perfect)" and the personalised setup "where the real value lives". She keeps it on "draft only, never send", answers an evening check-in email by voice-to-text, and ran out of credits in month one ([JatGPT](https://jatgpt.substack.com/p/town-ai-assistant-guide)).
- A B2B reviewer called background mode "the main reason to buy it". The same reviewer could not confirm SCIM, granular roles or **exportable audit logs**, and advised keeping "approvals on for anything that leaves the building" ([Cascade Insights](https://www.cascadeinsights.com/a-market-researchers-review-town/)).

The most repeated complaint is unpredictable credit cost: "You can't price a routine before running it" ([eesel](https://www.eesel.ai/blog/town-ai-review)). No public report was found of Town taking a wrong action. That is partly because the defaults ask first and users keep them that way, so it shows careful users, not proof that the system is safe.

Read this evidence for what it can support. It confirms which patterns people notice and like: proactive suggestions, a background briefing, a memory they can check, and approvals they keep on. It cannot show whether Town's quality holds up for a broad user base. The "always-on helpful" impression the owner has is mainly a product of Town's design, and that is the part Radar can copy.

## Radar already matches Town's discipline, and beats it on undo and evidence

Radar's steps 1 and 2 have been live since **2026-10-31**:

- Code produces 16 finding kinds and the proposals that follow from them ([AgentModel.kt](../backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt)).
- Routines send a Monday weekly briefing, a renewal countdown and a changes email ([RoutineClock.kt](../backend/src/main/kotlin/com/licencereclaim/agent/RoutineClock.kt)).
- An admin approves releases in the app. `ActionExecutor` re-reads the seat, writes to Google, keeps the request and response in `action_evidence` for 365 days, and offers a 14-day undo ([step-2 rulings](../docs/decisions/2026-10-31-agent-step2-rulings.md)).

Production is narrower than that design:

- `AI_ENABLED=false`, so every email is the template ([STATUS.md §0](../docs/STATUS.md)).
- Suspensions are off because `admin.directory.user` is not verified (ruling 91).
- The only live write is releasing or re-assigning a licence, and it has run only on a test user (2026-11-03).
- The email links only to "Review in the app" ([BriefingTemplate.kt](../backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt)).

Steps 3 and 4 exist only in the [agent spec](../docs/superpowers/specs/2026-10-28-workspace-agent-design.md). Neither flag (`AGENT_INBOUND_ENABLED`, `AGENT_CHAT_ENABLED`) exists in code.

| Area | Town | Radar today | Verdict |
|---|---|---|---|
| First value | Profile of you, about 90 s after consent; user corrects it | Free euro number after the first scan; one sample briefing, never names a seat | **Adapt.** Add a "your domain as I see it" profile after the number |
| Memory | Profile, Memories, nightly Wiki; editable; "memory can't override a setting" | 3 rule kinds (ignore seat/OU/kind), visible and deletable; declared plan, renewal and currency; no model memory | **Borrow** the two rules. **Adapt** structured dismiss reasons. **Don't copy** a model-synthesized wiki |
| Routines | Trigger + instructions + tools + mode; custom by chat or email; "Run" button | 3 fixed routines offered; opt-in; paid | **Borrow** "comes with the account". **Later**, custom routines compiled to definitions |
| Briefing | Rank by consequence; 0-3 items; deduplicate over 7 days; a one-line quiet day | Headline, NUMBER, CHANGES, PROPOSE (at most 5), WATCH; validator; template only in production | Already close. **Borrow** the quiet line and a "what I did" part |
| Approval | Cards with reasoning; Allow, Reject or Switch to auto; Allow all runs once; email, push, Slack, SMS "yes" | In-app cards with evidence; Approve all (up to 200, explicit ids); fresh-read check; undo | **Borrow** reachability from email. **Don't copy** "Switch to auto" |
| Autonomy | Progressive trust; about 10 approvals then an offer; new routines start in Auto | Every write approved; nothing automatic by design | **Don't copy** for writes |
| Reply by email | Agent's own inbox; replies stay in the thread; STOP | Not built; `Message-ID` stored but not sent | **Adapt** with a closed grammar and a verified sender |
| Conversation | One main chat; threads; 7 channels | Not built; spec: `/chat` with read tools, gated on ZDR | **Adapt** as a panel beside the cards |
| Persona | User-named, with avatar, own address and phone number | Fixed "Radar", `radar@workspaceradar.com` | **Keep**. Borrow only the self-identifying signature |
| Scope | `gmail.modify`, Drive, Calendar; CASA Tier 2 | Four verified sensitive scopes; three Google writes | **Don't copy** |
| Price | Credits, $0 to $199; about $100 onboarding compute | €5 or €15 a month, flat; the number stays free | **Keep** flat, and say so |
| Audit | Action log with reasoning; no undo; export not confirmed | Google's request and response verbatim; undo; `ArchitectureTest` allow-list | **Ahead.** Add an export |

Radar already sits at Town's strictest point everywhere it counts. The briefing validator enforces "evidence before claims" more strictly than Town's prompt-level "say so when the evidence is thin" ([BriefingValidator.kt](../backend/src/main/kotlin/com/licencereclaim/agent/BriefingValidator.kt)). Town keeps permissions outside the model, and so does Radar: approval is a row state that code checks, and `ArchitectureTest` limits the Google writes to three. Town has no rollback. Radar's 14-day undo, with Google's response kept as evidence, is a real advantage. The 2026-11-05 pain-point research already named it part of the differentiator that survives ([admin pain points report](Google%20Workspace%20admin%20pain%20points.md)). It belongs in the briefing's own wording, because Town's docs ("sent messages can't be unsent") and alfred_'s docs both say outright that "a sent email can't be unsent" ([alfred_ docs](https://get-alfred.ai/docs/trust/approvals)).

## Town's trust ramp ends where a licence change begins

Town's dividing line is whether other people would see an action. Read, label and draft run freely; whatever others would see waits for approval. That line does not carry over to Radar. A licence release changes Google's bill and a person's access even if nobody "sees" it, so under Rule 8 every Radar write sits permanently on the "ask" side. That rules out four Town mechanisms: "Switch to auto mode", per-tool "Always allow", the offer after about ten approvals to stop asking, and Town's newer default that "New routines start in auto mode" ([Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)). None of them should be offered for writes, however often an admin approves.

The admin's approval history can still teach Radar something. It can change *what Radar proposes and how it reports*, but never *what Radar executes unasked*. Town's own drift shows the risk: a product that started with "no tool for sending email" ended up with auto defaults within five months. A licence agent that drifts the same way loses the only promise its buyers pay for.

Context is the second thing that does not fit. Town's sense of "knowing you" comes from reading sent mail, the calendar and Drive. That needs restricted scopes, CASA and about $100 of compute per user. Radar has none of these and should get none of them (Rule 1, and a €5 price). Radar's equivalent of context is what the domain itself shows: Reports activity, SKUs, admin roles, plus the facts the admin declares.

Third, Town's multi-channel reach (Slack, SMS, WhatsApp, phone) is out of scope in Radar's spec. Town's own docs say messaging apps are unreliable for proactive messages ([Messaging Channels](https://www.town.com/docs/integrations/messaging-channels)), so email plus the app is enough.

Fourth, the cartoon persona and the "Get your own Townie" loop are built for prosumers. Radar's buyer is an IT owner, who gets more from a plain, consistent "Radar" that signs its mail and states what it will never do. That is already how Radar is set up.

The steelman for more autonomy also deserves an answer. An SMB admin with 40 idle seats may find 40 approvals tedious. Radar already handles this the way Town's "Allow all" does: one confirmed action over an explicit list, with no lasting permission change (ruling 75). The right fix for tedium is a better batch: a single "approve these N releases (€X a month)" decision, reachable from the email. A standing policy is not the fix.

## Ranked recommendations for steps 3 and 4

The order follows impact divided by prerequisites. The first three need no model, no new scope and no new AWS rights. Step 3 can then ship without Bedrock, and step 4 waits on Bedrock zero data retention and a measured cost per turn.

| Rank | What | Step | Motivating evidence | Prerequisites |
|---|---|---|---|---|
| 1 | Weekly briefing on at upgrade, a "what I did" part, and a one-line quiet week | Before 3 | Town's briefing "comes with every new Town account"; "on a genuinely quiet day, say so in a line" | None. Spec already says "on for paid"; ruling 16 planned auto-enable |
| 2 | Signed approve links that open a confirm page (POST executes), plus an "approve these N (€X/month)" link | 3a | Town's approval emails with approve-all; email scanners consume GET links; n8n's broken email buttons | `/a/{token}` route; names-on rule; send the `Message-ID` header now |
| 3 | A "your domain as I see it" profile after the first number, with three closed questions | Before 3 | Town's 90-second dossier and "Correct anything that's off"; routine pages that tell the agent to "ask me the critical questions" | None. Feeds plan type and renewal date |
| 4 | Reply-by-email with a closed reply grammar that code parses; the model only sorts leftovers; model-read approvals are confirmed back | 3b | "Reply to it to hand anything straight back"; alfred_'s "reply 1 to approve…"; the Rule of Two | SES receiving, S3 and IAM; verified sender; names on |
| 5 | Closed decline reasons that become visible rules; Town's memory rules written into the spec | 3 and 4 | Town's dismiss reasons; "A memory can't override a setting" | None |
| 6 | Export `action_evidence` as CSV or JSON from Activity | Any | Buyers fault Town for no confirmed exportable audit log | None |
| 7 | Chat as a "question the scan" panel; approvals stay on cards | 4 | Town 2.0 kept "Needs attention"; LangChain moved approvals into an inbox | Bedrock ZDR; cost per turn measured |
| 8 | Plain-language routines compiled to deterministic definitions, with a dry run | After 4 | Town's configuration preview and "run it and show me" | Step 4 engine |

### Rank 1: make the briefing turn up unasked, and make it report what Radar did

The single largest reason Town feels "always on" is that the briefing exists before the user asks for it ([Morning Briefing](https://www.town.com/routines/morning-briefing)). Radar does the opposite. Paying admins must switch the weekly briefing on, contrary to the spec's "on for paid tenants", and the planned auto-enable on upgrade is unbuilt ([step-1 rulings](../docs/decisions/2026-10-28-agent-step1-rulings.md), ruling 16). Paying is an explicit act, the recipient is the OAuth admin who already got the sample briefing, and one-click unsubscribe is in every header. So switching the weekly on at upgrade does not breach Rule 4.

Two content changes complete the loop:

- **A "what I did" part.** For example: "Since last Monday you approved 3 releases, €41.60 a month, each undoable until 2026-11-21". It is unbuilt per ruling 68. Town's appeal includes closing loops ("Close the loop. Your Townie follows up when someone goes quiet", [CC your Townie](https://www.town.com/docs/using-town/cc-your-townie)), and today Radar's only summary of actions is "Done recently" on Home.
- **A one-line quiet week.** Use it when nothing changed and nothing is proposed, following Town's own rule. If the template does not already produce one, add it.

Neither change needs the model, and both pass the existing validator because the figures come from the facts.

### Rank 2: let the email carry the decision, through a page a scanner cannot trigger

Each proposal line already links to its own card (`/p/{id}`, built in [BriefingComposer.kt](../backend/src/main/kotlin/com/licencereclaim/agent/BriefingComposer.kt)). That page sits behind the app's sign-in, so the admin first needs a live session. The next step is the spec's signed link (§3.4). An HMAC over the tenant, proposal, verb and expiry opens a signed-out confirm page. **GET only shows, and only POST executes**, because Outlook Safe Links and Mimecast pre-fetch links and consume one-time tokens ([Stytch](https://stytch.com/docs/multi-tenant-auth/authentication/magic-links/overview.md); [Descope](https://docs.descope.com/conditions/email-scanner)). n8n's emailed approve buttons show what goes wrong otherwise: a click returned "No action required", and some buttons carried no real link ([n8n community](https://community.n8n.io/t/send-message-and-wait-for-response-in-gmail-not-working-no-action-required/228113)). Add one batch link, "Approve these N releases (€X a month)". It should open a confirm page that lists every seat and the total, and that runs once without changing any setting. Town's approval emails have offered "bulk approve-all" since March ([Updates](https://www.town.com/updates)).

Keep the spec rule that signed-out approval works only with names in email switched on. With names off, the link keeps opening the signed-in card. Send the stored `Message-ID` as a real header now, since step 3's reply matching depends on it ([STATUS.md](../docs/STATUS.md)). This step needs no model and no inbound mail, so it can ship while `AI_ENABLED` stays off.

### Rank 3: show the domain back to the admin and ask them to correct it

Town's first a-ha is "here is who I think you are — correct anything that's off" ([What is Town?](https://www.town.com/docs/getting-started)). Radar's equivalent goes on Home, under the free number and never in front of it (Rule 4). It is a short profile of the domain:

- licensed seats by SKU
- how many seats the scan could judge
- the admins and whether there is a sole super admin
- the plan type as Radar currently assumes it
- the renewal date, or "unknown"

Then ask three closed questions, the way Town's routine pages tell the agent to "ask me the critical questions" ([Subscription Waste Review](https://www.town.com/routines/subscription-waste-review)):

- Which plan are you on?
- When does it renew?
- Are any of these seats shared mailboxes or archive accounts I should leave alone?

Each answer writes a declared fact or an ignore rule that already exists. Plan type and renewal date drive the "realisable now / at renewal" wording and the renewal countdown ([CLAUDE.md §9](../CLAUDE.md)), so this one screen improves every later briefing. No model is involved, and nothing about a person reaches one.

### Rank 4: step 3 replies through a closed reply grammar first, with the model as a fallback

The spec has the model classify every reply ([agent spec §3.5](../docs/superpowers/specs/2026-10-28-workspace-agent-design.md)). That ties step 3 to Bedrock, which is off in production and limited by an IAM user that can only call `ses:SendEmail`. The better order is alfred_'s:

- Number the proposals in the email.
- Accept a small, closed set of replies that code parses: "yes 1 3", "no 2", "snooze", "stop".
- Treat "a 'yes' that includes a change" as a change, not an approval ([alfred_ docs](https://get-alfred.ai/docs/trust/approvals)).

Code alone then handles the common cases. The model, when enabled, only sorts what is left into QUESTION or UNCLEAR.

A model-interpreted approval should never execute directly. Radar should reply "You asked me to release seats 1 and 3, €41.60 a month — reply YES to confirm". The reason is the Agents Rule of Two. Inbound email (untrusted input), directory data (private data) and a Google write (a change of state) in one session require human supervision ([Willison on the Rule of Two](https://simonwillison.net/2025/Nov/2/new-prompt-injection-papers/)). Here the admin's reply is the approval, but the model's reading of that reply is the weak point.

On the security side, the spec already requires `In-Reply-To` to match and `From` to equal the recipient. Add these:

- **A per-message token in `Reply-To`** (`radar+token@…`). It is not carried along when the email is forwarded ([GitLab issue 1360](https://gitlab.com/gitlab-org/gitlab-ce/issues/1360)).
- **DKIM aligned with the admin's domain, and DMARC pass.** SPF, DKIM and DMARC do not validate `Reply-To` or display names ([IRONSCALES](https://ironscales.com/threat-intelligence/genuine-docusign-link-reply-to-trap-unauthenticated-domain)).
- **Quoted text stripped** ([Forgejo](https://forgejo.org/docs/latest/user/incoming/)).
- **No other recipient on the thread is ever authorised.**
- **A reply can only select among proposals Radar already made.** It can never name a new target (the Action-Selector pattern, [Willison](https://simonwillison.net/2025/Jun/13/prompt-injection-design-patterns/)).
- **Every reply gets a confirmation email** saying what was understood and what was done, as Town does for routine changes ([Email](https://www.town.com/docs/using-town/email)).

One gap exists today. `BriefingValidator` and `TextChecks` have no URL or link check (verified in code for this report). Add one before any model sees reply text, because a model-built link was the exfiltration channel in both EchoLeak ([The Hacker News](https://thehackernews.com/2025/06/zero-click-ai-vulnerability-exposes.html)) and the Superhuman case ([PromptArmor](https://promptarmor.com/resources/superhuman-ai-exfiltrates-emails)).

Names-off remains the hard trade-off. Under the spec, a reply approval with names off answers with an app link, so most admins on the default setting will never approve by reply. The honest fix is to make the choice at the moment it matters. The first time an admin replies "yes", Radar should explain that approving by reply needs names in email, and offer the switch with its audit record.

### Rank 5: decline reasons become rules the admin can see

The decline dialog promises "It helps me propose better next time". In the code read, the free-text reason is stored and nothing learns from it ([AgentModel.kt](../backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt); [ProposalCard.tsx](../frontend/src/screens/ProposalCard.tsx)). Replace it with closed reasons that map to rules: "shared mailbox", "on leave until…", "kept for compliance", "never this person". Each one writes an ignore rule or a dated snooze that appears in "What I've been told". This copies Town's dismiss reasons ([Suggestions](https://www.town.com/docs/features/suggestions)).

Write Town's two rules into the step-4 spec as invariants. First, a preference can narrow what Radar proposes or says but can never widen what it may do. Second, a correction made in chat is not saved until the admin confirms it as a rule ([Context & Memory](https://www.town.com/docs/features/context-and-memory)). The spec's `set_preference` tool should always render its result as a rule card the admin confirms.

### Rank 6: export the evidence admins already ask competitors for

The criticism security buyers raise first about Town is that its audit log is not confirmed to be exportable ([Cascade Insights](https://www.cascadeinsights.com/a-market-researchers-review-town/)). Radar already keeps more than Town's what, when, why and result: it keeps Google's request and response verbatim. A CSV or JSON export in Activity costs little, answers that buyer question directly, and makes Rule 9 something an auditor can hold.

### Rank 7: step 4 is a question-the-scan panel, and approval stays on the card

Town 2.0 moved to "one main chat", but it kept a "Needs attention" surface for decisions. LangChain moved approvals out of chat into a dedicated agent inbox because notifications got lost ([LangChain](https://www.langchain.com/blog/introducing-ambient-agents)). For Radar, chat should be a panel on Home, and the same engine should answer QUESTION replies by email. It should answer "show me the list" questions over data Radar already holds, using the spec's read tools: who is suspended, what renews when, who forwards outside. Every figure must come from that turn's tool results. `draft_proposal` should return a normal proposal card, and approval happens only by clicking that card, never by chat text.

Copy Town's "short progress updates instead of every step" ([The new Town](https://www.town.com/docs/getting-started/the-new-town)). Keep the spec's gate of Bedrock ZDR before names reach a prompt. Add a second gate: measure the Bedrock cost per turn before fixing the limit of 20 turns a day. Town's credit complaints and its $100 onboarding cost show how agent compute grows, and at €5 a month Radar has no room for it. Town routes each job to the "appropriate AI model" ([Series B post](https://town.com/operate-at-the-speed-of-ai)). If Opus 5 turns out too costly for routine chat, choosing a model per task is an owner decision, not something to settle in this report.

### Rank 8: plain-language routines that compile to definitions and show a dry run

Later, adopt Town's routine wizard in Radar's terms ([Building Routines](https://www.town.com/docs/routines/custom-routines/wizard)). The admin types a sentence such as "Tell me the day any super admin stops signing in". The model turns it into a saved routine definition and shows it as a configuration preview. A **dry run** then renders the email Radar would have sent from the latest scan. The deterministic engine runs it from then on. This matches Town's own advice to use code for routines that must "follow exact steps every time" ([Custom Routines](https://www.town.com/docs/routines/custom-routines)) and Radar's "code decides". A good first built-in is an "act-by" reminder for a deleted user's 20-day restore window. Its precision is limited by the gap between scans.

## Radar's docs and code disagree in ten places

The research on Radar's current state found these disagreements. Fixing them is cheap, and several of them affect what an admin is promised.

| # | Docs say | Code or production does | Where |
|---|---|---|---|
| 1 | Agent spec header: "Nothing in it is built" | Steps 1–2 built and live since 2026-10-31 | [agent spec](../docs/superpowers/specs/2026-10-28-workspace-agent-design.md) lines 3–4 |
| 2 | Renewal countdown at 90, 30 and 7 days (spec §2.4) | 90, 30 and 16 days | [RoutineClock.kt](../backend/src/main/kotlin/com/licencereclaim/agent/RoutineClock.kt):22 |
| 3 | STATUS §4 and FEATURES: only WEEKLY_BRIEFING and CHANGES are offered | RENEWAL_COUNTDOWN is offered too (since 2026-11-05) | [STATUS.md](../docs/STATUS.md):296–297, 311–314; `AgentController.kt`:622 |
| 4 | Spec §2.5: 7 preference kinds (incl. QUIET_HOURS, LANGUAGE, NAMES_IN_EMAIL, SNOOZE) | 3 kinds (IGNORE_SEAT/OU/KIND); the others are columns, or not built | [AgentModel.kt](../backend/src/main/kotlin/com/licencereclaim/agent/AgentModel.kt):153 |
| 5 | Spec §3.1: email has Approve / Not this one buttons and "just reply to this email" | Only "Review in the app" links (step 3, unbuilt) | [BriefingTemplate.kt](../backend/src/main/kotlin/com/licencereclaim/agent/BriefingTemplate.kt):285, 292 |
| 6 | Spec: weekly briefing "on for paid tenants" | Opt-in; auto-enable on upgrade unbuilt | [step-1 rulings](../docs/decisions/2026-10-28-agent-step1-rulings.md), ruling 16 |
| 7 | Spec §3.3: sender `agent@workspaceradar.com` | Live sender `radar@workspaceradar.com` | `infra/lightsail/turn-on-agent.sh`:27 |
| 8 | CLAUDE.md §1: the app "releases the licence or suspends the user" | Suspensions off in production (ruling 91); only noted elsewhere in CLAUDE.md | [CLAUDE.md](../CLAUDE.md) |
| 9 | CLAUDE.md: Bedrock "may reword" the briefing | `AI_ENABLED=false`; every live email is the template | [STATUS.md §0](../docs/STATUS.md) |
| 10 | Decline dialog: "It helps me propose better next time"; spec plans the reply table as V26 | No logic reads the free-text reason (inferred from the code read); V26 is already taken | `ProposalCard.tsx`; [agent spec §8](../docs/superpowers/specs/2026-10-28-workspace-agent-design.md) |

Item 10 is a promise in the product's own wording that the code does not keep. Rank 5 above would make it true.

## Conclusion

Town shows that an agent feels helpful mostly because of its timing, brevity, reachability and candour, and much less because of how much it is allowed to do. Its two most admired moments, the dossier in 90 seconds and a briefing that arrives unasked, cost Radar nothing to reproduce in its own terms. A domain profile after the first number and a weekly briefing switched on at upgrade use no model and no new scope. They are also the cheapest steps in the plan. Town's lesson for step 3 is not "let the model read replies". It is "make the email a place where decisions happen". A signed confirm page and a closed reply grammar that code parses do that without waiting for Bedrock.

Town's five-month drift from "no tool for sending email" to "new routines start in auto mode" is the clearest warning. Autonomy is exactly what grows quietly once users click "allow" 95% of the time. Radar's version of trust growing over time should be better batches, better rules and better explanations, never fewer approvals. Its undo, and Google's response kept verbatim, are things Town does not offer, so Radar's emails should state them in so many words. The evidence that Town *works* well for ordinary users is still mostly Town's own. Copy the design patterns because they are well reasoned, not because users have shown that they work.
