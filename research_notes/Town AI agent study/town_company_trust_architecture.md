# Town (town.com): company, pricing, trust/safety and agent architecture

Researched 2026-11-07. All sources are public web pages fetched that day. "Stated" = the company or press says so; "Inference" = my reading, labelled. Several items come from third-party podcast summaries rather than transcripts; these are flagged.

**Identity check (ambiguity).** The subject is **Town.com, Inc.**, maker of "Townies" (personal AI assistants), site town.com, X @TownAI ([town.com](https://www.town.com/)). Do not confuse with **Val Town's "Townie"**, an unrelated coding agent inside the Val Town editor that runs on Claude 4.5 models ([docs.val.town](https://docs.val.town/guides/prompting/townie)). Searches for "Townie + Claude" return Val Town material, not Town.com. Town.com's founders previously ran an AI tax-preparation startup; I found no source giving that company's name, so I cannot say whether it traded as "Town" ([Scuttlebutt summary of a16z podcast](https://daily.scuttlebutt.co/p/this-was-not-going-to-be-a-venture)).

## 1. Company: founders, funding, launch, team, target user, vision

### Takeaway
Town is a San Francisco startup founded in late 2024 by ex-Plaid CTO Jean-Denis Greze and ex-Google applied-AI director Tony Vincent, after they shut down a profitable-ish AI tax-prep business. It launched publicly on 2026-06-03, raised a $55M Series A (June 2026, a16z) and a $108M Series B at a $1B valuation (2026-10-19, Forerunner + Menlo), and is moving from a "prosumer" personal assistant to "one Townie per employee" for teams.

### Cited Findings
- Legal entity: Town.com, Inc. Tagline "Learns how you work, then gets to work." Each user gets a named "Townie" (e.g. Bo, Plum, Wisp) with its own email address — [town.com homepage](https://www.town.com/)
- Founders: **Jean-Denis Greze** (CEO; CTO of Plaid for seven years; earlier Dropbox engineer) and **Tony Vincent** (former director of applied AI at Google). Founded **late 2024** — [Fortune, 2026-06-03](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/); [WorkOS, 2026-08-07](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Vincent previously co-founded Aspen Designs (acquired by Google) and Sold Inc. (bought by Dropbox in 2013); the two met at Dropbox — [SiliconANGLE, 2026-10-19](https://siliconangle.com/2026/10/19/ai-work-assistant-startup-town-secures-unicorn-status-after-raising-108m-just-weeks-after-launching/)
- Origin: Greze's previous startup did AI tax preparation for small and mid-size businesses; year-one revenue under $1M, year two tracking to $2.5–3M; he shut it because "This was not going to be a venture-scale company" (annual purchase, no daily habit, distribution problem). The pivot idea came from the email/calendar overhead around tax clients — [Scuttlebutt summary of a16z podcast with Alex Rampell, 2026-10-19/20](https://daily.scuttlebutt.co/p/this-was-not-going-to-be-a-venture); [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Prototype built in two weeks, ~20 DAU within days — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Public launch: "Walking Alongside: Why We Built Town", by both founders, dated **2026-06-03** (same day as the Series A press) — [town.com/why-we-built-town](https://town.com/why-we-built-town)
- **Series A: $55M**, led by Andreessen Horowitz, with Forerunner, First Round, Alt Capital, Conviction (June 2026) — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)
- **Series B: $108M at $1B valuation**, 2026-10-19, co-led by Forerunner Ventures and Menlo Ventures; a16z, First Round, Serena Ventures, Better Tomorrow, Precedent, Scribble, Sparked and angels participated. Reported total raised: $160M — [SiliconANGLE](https://siliconangle.com/2026/10/19/ai-work-assistant-startup-town-secures-unicorn-status-after-raising-108m-just-weeks-after-launching/); [Town Series B post, 2026-10-19](https://town.com/operate-at-the-speed-of-ai). Note: $55M + $108M = $163M, not $160M; the discrepancy is unexplained in the sources.
- Angels named in job ads: Zach Perret (Plaid CEO), Soleio Cuervo, Scott Belsky. Job ads say "Four months after our public launch, we became a $1B company" — [Ashby job board API, fetched 2026-11-07](https://api.ashbyhq.com/posting-api/job-board/town)
- Traction: ~10,000 users and 99% two-month retention among users who built at least one custom automation (June 2026) — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/). Revenue run rate "in the millions of dollars" weeks after launch (per Menlo, an investor) — [SiliconANGLE](https://siliconangle.com/2026/10/19/ai-work-assistant-startup-town-secures-unicorn-status-after-raising-108m-just-weeks-after-launching/). "Thousands of businesses" rely on Townies daily — [Town Series B post](https://town.com/operate-at-the-speed-of-ai). Greze: net revenue retention "really high" — [Platformer, 2026-08-13](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)
- Team size: not disclosed. Careers page says an applicant would be "one of our first 60 employees"; 16 open roles; in-person 5 days/week in SF Financial District, plus NYC — [town.com/careers](https://town.com/careers)
- Target user: initially "prosumers" whose use is ~70–80% work; notable cohorts include Australian plumbers triaging email — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/). Parents and executive assistants are a "top-three user group" — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/). Launch essay names an executive coach, an SMB owner with 15 staff, a teacher, a busy parent — [why-we-built-town](https://town.com/why-we-built-town)
- Shift to teams: Series B framing is "Townies that work together, so whole teams and organizations can move at the speed of AI"; company context "should belong to the company that built it" and can be taken away if the company leaves — [Town Series B post](https://town.com/operate-at-the-speed-of-ai). Job ads now say "Town is building the AI coworker for every team" — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)
- Vision quotes: "The hard problem isn't the model or the benchmarks. It's the relationship."; names and faces are deliberate ("Give it a name and it stops feeling like a tool you operate") — [why-we-built-town](https://town.com/why-we-built-town). "This is an agent that you pay for, that is for you" — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only). "this isn't a chatbot. It's yours." — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)
- Self-organizing company: a shared company knowledge base assembled from members' Townies, "coming soon" as of August; small high-trust companies will adopt first — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)

### Inferences
- The founders' pedigree (Plaid = a company whose whole business is user-consented OAuth-style access to sensitive accounts) plausibly explains the unusually explicit trust posture (draft-first, no staff DB access, CASA, SOC 2 within months).
- The trajectory is consumer/prosumer → SMB teams → enterprise, which is the opposite of a Workspace-admin tool's entry point; Town's buyer is the end user, not the admin.

### Gaps
- No exact headcount, user count after June, or revenue figure is public.
- Name of the prior tax company not found.

## 2. Pricing and packaging

### Takeaway
Credit-metered freemium: Free ($0, 30 chat messages/month), Starter $15/mo, Pro $49/mo annual, Power $99, Power Plus $199; Team tiers with pooled credits; 7-day Pro trial; overage off by default ($0 cap). The CEO calls it "pretty expensive" because onboarding alone costs ~$100 per user in compute.

### Cited Findings
- Individual plans (per user, annual billing saves 20%; Starter monthly only) — [town.com/pricing](https://town.com/pricing):
  - Free: $0, no card; 30 chat messages/mo, weekly briefing, all integrations, assistant reachable on email, Slack, WhatsApp, Telegram.
  - Starter: $15/mo, 1,250 credits; daily briefing, auto-inbox triage, drafts, scheduling, 2 custom daily routines, 10 research lookups, 15 meeting briefings.
  - Pro: $49/mo (annual), 5,000 credits; unlimited custom routines, automatic meeting briefings, 50 research lookups, assistant-to-assistant collaboration, pay-as-you-go overage.
  - Power: $99/mo (annual), 12,000 credits; 150 lookups, **"priority model routing"**, higher concurrent-routine limits.
  - Power Plus: $199/mo (annual), 40,000 credits; unlimited lookups, early access, 2-business-day email SLA.
- Team plans: Team Free (shared integrations, installable routines, skills, access rules; no pooled credits, no team background routines); Team (6,000 pooled credits/seat); Team Plus (18,000/seat, priority model routing); Enterprise (contact sales, annual commitment, security review). Per-seat price not shown on the page — [town.com/pricing](https://town.com/pricing)
- Overage rates $0.044 (Pro) to $0.030 (Team Plus) per credit; every account's overage cap defaults to **$0**; monthly spend cap with live tally — [town.com/pricing](https://town.com/pricing)
- Trial: 7-day Pro trial for new individuals, ends at 7 days or when trial credits run out, then drops to Free. No refunds. On cancel/failed payment data is kept, paid features (custom workflows, automations, research lookups, priority routing, extra email accounts) are paused — [town.com/pricing](https://town.com/pricing)
- Greze: "Our product is pretty expensive"; most people pay $49–59/month; onboarding costs about **$100 per user over the first two weeks**, mostly from the background wiki build; wants to cut prices but costs make it hard — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)
- A third-party comparison lists "Town Pro $59" (likely the monthly price) — [eesel.ai](https://www.eesel.ai/blog/town-ai-alternatives)

### Inferences
- Credits + "priority model routing" as a paid feature implies model choice is a cost lever exposed in packaging: cheaper/slower models for lower tiers.
- Default-$0 overage cap is a trust feature in billing form: the agent can never spend the user's money beyond plan without an explicit change.

### Gaps
- Team per-seat prices; what a credit maps to (tokens? runs?) is not specified beyond "chats and workflow runs".

## 3. Trust, privacy and safety

### Takeaway
Town pairs heavy compliance (SOC 2 Type 2, CASA Tier 2 for restricted Gmail scope, pentests, DPA, public sub-processor list) with a product-level permission system: thread modes (Auto/Balanced/Strict), routine modes (Auto/Human in the Loop), per-tool overrides, approval cards with reasoning, a "lethal trifecta" auto-safeguard, and a full per-routine action log. Its public stance evolved from strictly draft-only (no send tool, mid-2026) to approval-gated sending with Auto defaults for many surfaces (docs as of Nov 2026).

### Cited Findings
**Data accessed / Google scopes**
- Per-user OAuth, **no domain-wide delegation**. Base scopes: `gmail.modify` (read, draft, send, label), `calendar.events`, `calendar.events.freebusy`, `calendar.calendarlist.readonly`, `cloud-identity.groups.readonly`; optional `drive`, `documents`, `spreadsheets`, `presentations`, `contacts`. Admin guide walks Workspace admins through Manage App Access (Specific Google data / Trusted / Limited / Blocked), warns "Limited" is fragile because Gmail is high-risk, notes Context-Aware Access can block it, and promises to notify customers before adding scopes. Public client ID is published — [town.com/docs/admin-setup/google-workspace](https://town.com/docs/admin-setup/google-workspace)
- Does not copy or index the inbox; pulls only what a task needs via federated search ("we use the search engines of Gmail, Calendar, Notion, all the other services") — [town.com/trust](https://town.com/trust); [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)

**Certifications and verification**
- SOC 2 Type 2; Trust Center (trust.town.com) offers SOC 2 Type 1 and Type 2 reports, latest pentest, and a **CASA Tier 2 assessment against OWASP ASVS** under self-serve NDA — [town.com/trust](https://town.com/trust); [town.com/features/security](https://town.com/features/security)
- Compliance run via **Vanta** (TechOps job ad: "Operate the SOC 2 calendar and Vanta") — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)

**Retention, encryption, access**
- TLS 1.2/1.3 in transit, AES-256-GCM at rest, extra application-level encryption for connected-account tokens; US-hosted on Convex and AWS with tenant isolation; "Not zero-knowledge" — [town.com/trust](https://town.com/trust); [town.com/docs/safety](https://town.com/docs/safety)
- "No team member has production database access"; sessions accessed only at user request or "with explicit CEO or CPO approval" — [town.com/features/security](https://town.com/features/security). Support tickets have a checkbox to let staff view a session — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)
- Retention: Greze (Aug 2026) said sessions are deleted after **15 days** except memory sessions — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/); the trust page instead says "Session history and memories are stored encrypted until deletion" — [town.com/trust](https://town.com/trust). **Conflict, unresolved.** Account deletion: soft-delete immediately, purge within 30 days (legal hold and audit records excepted) — [town.com/docs/safety](https://town.com/docs/safety)
- Training: off by default ("Improve Town for everyone" toggle); Gmail/Calendar/Drive data never used for training; provider contracts bar training — [town.com/trust](https://town.com/trust)
- Enterprise MSA bars employers from reading employees' Townie conversations — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)

**Sub-processors (list dated 2026-10-28)** — [town.com/subprocessors](https://town.com/subprocessors)
- Core: Convex (backend, DB, files, realtime sync), Vercel, Sentry, Statsig (analytics/flags), **Anthropic (LLM)**, Resend, SendGrid, Apple APNs, Axiom (logs).
- Conditional: **OpenAI, OpenRouter, Baseten (open-weight models), AWS Bedrock** (LLMs), ElevenLabs (voice), Reducto (doc parsing), Vapi (phone calls), Meta WhatsApp, Telegram, Linq (iMessage/SMS), **Pipedream (OAuth credential management and API execution for integrations)**, **E2B (sandboxed code execution for routine automation)**.

**Preventing unwanted actions (human-in-the-loop design)**
- Homepage promise: "Your Townie asks first ... before anything important goes out"; nothing is bought until the user approves payment — [town.com](https://www.town.com/)
- Security page: "Town never sends an email, modifies a document, or takes a destructive action without your explicit approval" unless configured otherwise; "Permissions reset when you start a new thread" — [town.com/features/security](https://town.com/features/security)
- **Thread modes**: Auto (anyone in thread can ask; asks only for potentially unsafe requests, e.g. actions beyond what was asked or requested by someone else), Balanced (only owner can make requests; asks for unsafe actions), Strict (asks before any sending, changing, sharing). Defaults: 1:1 threads Auto; group threads with all Trusted contacts Auto; any non-trusted participant → Balanced; unverifiable membership → Strict; mode can switch with a notice when someone joins — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals)
- **Routine modes**: Auto vs **Human in the Loop** (reads and private changes such as labels, archiving, drafts run immediately; actions others would see — email to others, calendar invites, Slack messages — wait). **New routines start in Auto; Team Routines always run in Auto.** — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals)
- **Per-tool permissions**: Auto / Ask each time / Always allow; "Risky tool combinations are flagged when you save a routine" — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals)
- Auto-approved by classification: read/search email, labels, archive, drafts, view calendar, read files, email yourself. Asks first when a chat combines private data + untrusted input + external sending (calendar events with attendees, Slack messages, GitHub commits/PRs, shared Sheets/Docs edits) — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals). Docs: "When a routine has access to private data, untrusted input, and external communication tools, extra protections kick in automatically" — [docs/safety](https://town.com/docs/safety). Security Engineer job ad explicitly names prompt injection, tool misuse and "the 'lethal trifecta' of untrusted input + sensitive data + external action" — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)
- Prompt-injection controls: input validation "blocks known manipulation patterns"; output validation "checks tool arguments before executing actions" — [docs/safety](https://town.com/docs/safety)
- **Trusted contacts**: opt-in, off-by-default allowlist of people/domains the assistant may email directly — [docs/safety](https://town.com/docs/safety)
- Approval cards: Allow / Reject / "Switch to auto mode" (a manual choice, not automatic escalation); each request shows routine, proposed action, the routine's reasoning and scope options; delivered in-app, Notifications page and chosen channel. Bulk Allow all / Reject all / Dismiss all, all confirmed and "cannot be undone"; large backlogs processed in batches — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals)
- Product caveats stated in docs: "Sent messages can't be unsent"; "Auto mode can affect many items quickly"; recommends "start restrictive ... and loosen as behavior proves reliable" — [docs/safety/modes-approvals](https://town.com/docs/safety/modes-approvals)
- Memories cannot override permissions: "Memories guide behavior but don't override settings, routines, or approval permissions" — [docs/features/context-and-memory](https://town.com/docs/features/context-and-memory)
- Audit: "Full action log for every routine," with reasoning for each step — [town.com/features/security](https://town.com/features/security). No undo/rollback feature is documented anywhere I found.

**Founder's trust doctrine (talks/interviews)**
- Draft-only by default at launch: the agent "has no tool for sending emails to external parties"; drafting is safe because a human still sends — [Platformer, 2026-08-13](https://www.platformer.news/town-interview-jean-denis-greze-assistants/); drafts land in the outbox, accept "a little less powerful ... smaller blast radius" — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Permission ladder: after ~10 approvals of the same action type Town asks whether to stop asking; the user must click; "you don't want the AI to be able to change its own permissions"; if users keep editing or not sending drafts, Town does not offer to automate — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only); [nosov.ai summary](https://nosov.ai/library/lib-2026-07-08-why-trust-is-the-bottleneck-for-agents-jean-denis/)
- Dignity as the bar: "You can never send an email that makes the user look stupid"; "you can earn trust over years and lose it in a minute"; early mistakes (bad times, ignored time zones) lose users on day three — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Mistakes named: biggest "egg on face" was meeting prep researching the wrong person with the same name; now for ambiguous names it includes both candidate bios and flags uncertainty; if unsure, asks rather than acts — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)
- Feedback: a bug button throughout the product; Town asks permission before reviewing trajectories; unsupported requests (trip planning) get "I can't help" plus an offer to capture feedback — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)

### Inferences
- **Drift from draft-only to auto-by-default is real.** Mid-2026 statements say no external send tool; Nov-2026 docs show send tools gated by mode, with new routines and 1:1 threads defaulting to Auto (which still asks for "potentially unsafe" actions). The homepage line "asks before anything important goes out" is therefore a classifier-dependent promise, not a hard rule. A third-party summary reports Greze said on First Round's "In Depth" podcast that Town started rolling back guardrails after users approved ~95% of actions; I could not verify the original ([search summary of podcast listing](https://podcasts.apple.com/us/podcast/in-depth/id1535886300?uo=4)) — treat as unverified.
- Gmail send capability comes from the restricted `gmail.modify` scope, which is why Town had to pass CASA Tier 2. A product that avoids restricted scopes (e.g. Admin SDK only) avoids that cost entirely; Town chose to pay it.
- The approval system is policy-at-the-tool-layer (per-tool settings, classification of read/private/external actions, trifecta detection, argument validation) rather than relying on the model's judgment — consistent with "memories don't override permissions".
- No undo is documented; Town's mitigation for irreversibility is pre-action approval and drafts, not post-action rollback.

### Gaps
- No public incident history, red-team results, or measured approval/edit rates beyond the ~95% anecdote (unverified).
- Whether the "~10 approvals → offer autonomy" ladder still exists in the product is not in the docs (the docs describe only a manual "Switch to auto mode" button).
- Google OAuth verification status per se is not stated beyond the CASA report.

## 4. Agent architecture (as far as public)

### Takeaway
A multi-provider LLM system (Anthropic as the core listed LLM sub-processor; OpenAI, OpenRouter, Baseten open-weight models and Bedrock conditionally) with deliberate per-task model routing, built on Convex (TypeScript reactive backend) + AWS + Vercel, with Pipedream for integration OAuth and E2B sandboxes for code steps. Memory is a self-written per-user "Wiki" (5–20 pages) acting as a map into live, federated searches of Gmail/Calendar/etc., plus scoped memories; routines are durable step-cached workflows with approval pauses, multiple trigger types, and callable sub-routines. Evals, retrieval and a "trust and autonomy system" are being built greenfield per current job ads.

### Cited Findings
**Models and routing**
- Sub-processors: Anthropic listed as a core LLM provider "for assistant and routine features"; OpenAI ("provider routing"), OpenRouter, Baseten (open-weight models), AWS Bedrock as conditional — [town.com/subprocessors](https://town.com/subprocessors)
- "We always use the appropriate AI model for each job"; provider-neutral — [Town Series B post](https://town.com/operate-at-the-speed-of-ai). Routes to "whichever AI lab is best at the moment" — [Scuttlebutt summary of a16z podcast](https://daily.scuttlebutt.co/p/this-was-not-going-to-be-a-venture) (secondary summary)
- "Priority model routing" is a paid-tier feature — [town.com/pricing](https://town.com/pricing)
- Evals job: build "model routing that puts the right model in the right place balancing cost, quality, and speed", "golden datasets and the labeling loop", online evaluation, and measure "multi-step agent trajectories"; described as a 0→1 build (posted 2026-08-29) — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)
- Greze: "only since last November have LLMs been good enough to work over all of this data" (said Aug 2026, i.e. ~Nov 2025) — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/). Specific model names never stated publicly.
- Approval history "effectively serves as the evaluation set" — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)

**Stack and infrastructure**
- Convex: "Application backend, database, file storage, realtime sync"; Vercel hosting; Sentry; Statsig; Axiom logs; Resend/SendGrid email (inbound email processing for the Townie's own address) — [town.com/subprocessors](https://town.com/subprocessors)
- Pipedream for "OAuth credential management and API request execution for integrations"; E2B for "sandboxed code execution for routine automation" — [town.com/subprocessors](https://town.com/subprocessors)
- 60+ integrations plus custom MCP servers ("works in any MCP") — [town.com/docs](https://town.com/docs); [town.com](https://www.town.com/)
- Channels: web, iOS, Mac app, email (Townie address, CC your Townie, drafts in Apple Mail), Slack, WhatsApp, Telegram, iMessage/SMS (Linq), phone (Vapi), voice (ElevenLabs) — [town.com/docs](https://town.com/docs); [town.com/subprocessors](https://town.com/subprocessors)
- Backend job ad: "non-deterministic, cost-sensitive LLM workloads; real-time personalization across a growing knowledge graph; agent-to-agent protocols"; projects include "the orchestration layer for agentic workflows", "multi-provider LLM infrastructure", "the identity and knowledge layer", "the trust and autonomy system" — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)
- Product engineer ad: "Rethinking approvals, notifications, and the home screen -- the everyday surfaces that make or break trust in an agent"; "a suggestion engine that discovers what to automate" — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)

**Memory and context**
- Onboarding samples recent email and calendar to write a **wiki of ~5–20 pages**; the wiki is a "map" pointing to emails/events pulled into a session on demand; first-pass dossier in ~30–60 s, richer version built in the background over the first week — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/). In the first five minutes the assistant writes a user biography and offers 3–5 actions — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)
- Docs: Wiki (role, tone, greetings/sign-offs, preferences, people/projects) is user-editable; global memories, routine-specific memories, people notes; style learned from sent mail per account; connected tools (Slack, Notion, Drive, Linear, GitHub) "are searched only when a task needs them. They aren't stored as memory"; background cleanup merges duplicates and retires outdated facts, but explicit user instructions are protected; some routines deliberately run without profile/memories; mid-conversation corrections don't persist unless the user asks — [docs/features/context-and-memory](https://town.com/docs/features/context-and-memory)
- Retrieval layer being rebuilt: job ad for "one shared retrieval layer combining lexical and semantic search" (BM25, embeddings, ANN, hybrid, ranking), realtime + batch pipelines, groundwork for "a knowledge graph of people, companies, projects" — [Ashby](https://api.ashbyhq.com/posting-api/job-board/town)

**Routines (scheduling and execution)**
- Triggers: Manual; Incoming email (optionally per account); **Smart email trigger** (plain-language condition, pre-filters on sender/domain/subject; "If Town can't judge the condition for some reason, the routine runs anyway"); Outgoing email; Email to assistant; Schedule (daily, weekdays, weekly, custom such as every 2 hours, with timezone); Calendar start/end/RSVP/changed; Voice recording transcribed; Slack mention; authenticated Webhook; multiple triggers OR'ed — [docs/routines/custom-routines/triggers](https://town.com/docs/routines/custom-routines/triggers)
- Durable execution: each step's result is saved; on retry "Have I done this before?" → skip with saved result; "If a step needs your approval, the routine pauses" and resumes without repeating completed steps; progress is per-run; steps identified by name; advice to keep steps small and handle empty inputs — [docs/.../steps-and-caching](https://town.com/docs/routines/custom-routines/concepts/steps-and-caching)
- Sub-routines: a routine can call another mid-run (caller pauses, gets result) only if listed in its "Callable routines" card; guidance "Let code handle data gathering and formatting. Let AI handle writing and reasoning." — [docs/.../calling-agents](https://town.com/docs/routines/custom-routines/concepts/calling-agents)
- Routines are created by describing them in plain language (wizard), then set to a trigger/schedule; shareable/installable for teams — [town.com/docs](https://town.com/docs)
- Stock routines: Auto-inbox, Decline Cold Outreach, Morning Briefing (with audio), Meeting Briefing, Schedule Optimizer, Competitive Intel, Newsletter Digest, GitHub Reports, Relationship Reconnect, Deal Spotter — [town.com](https://www.town.com/)

**Multiplayer**
- Townies share "approved information" with each other and external parties — [SiliconANGLE](https://siliconangle.com/2026/10/19/ai-work-assistant-startup-town-secures-unicorn-status-after-raising-108m-just-weeks-after-launching/). Greze's proposed design: an LLM inside each data silo decides what derived signal (e.g. a 0.9 relationship score) is safe to publish without exposing emails — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)

### Inferences
- Convex + named durable steps + approval pause/resume strongly suggests routines run as Convex-backed durable workflows (Convex offers a workflow component with exactly this step-journal semantics). Not confirmed by Town.
- The split "code for data gathering, AI for writing/reasoning" plus E2B sandboxes implies the routine wizard compiles natural-language routines into code steps plus LLM steps, i.e. partially deterministic programs. Not confirmed.
- Using provider search APIs instead of indexing the mailbox was a privacy and cost choice; the new retrieval-layer hiring suggests they are moving toward an owned index, which may tension the "doesn't copy or index your inbox" claim later.
- Engineering lessons for an approval-gated Workspace-admin agent: (1) classify actions by visibility (read / private change / externally visible) and gate only the last class; (2) make approvals resumable mid-workflow with step caching so a pause costs nothing; (3) show reasoning + exact action on the approval card; (4) keep permissions outside memory/model control; (5) let accumulated approvals drive offers of autonomy, but require a human click; (6) bulk "approve all" needs confirmation and is irreversible; (7) per-run action logs with reasoning are table stakes.

### Gaps
- No engineering blog, GitHub repos, conference slides or architecture talk with model names, agent framework, prompt design, token costs per run, or eval metrics were found. Specific models, agent framework (custom vs SDK), and how the approval classifier works are not public.
- Retry policy, rate limits and missed-schedule catch-up are undocumented.

## 5. Positioning vs other email/personal AI agents

### Takeaway
Town positions as a relationship-style, proactive "chief of staff" that learns from history and runs routines, rather than an email client (Superhuman) or a draft-only inbox add-on (Fyxer) or a build-your-own-agent platform (Lindy). It explicitly competes with Google Gemini and Microsoft Copilot by betting platforms stay open.

### Cited Findings
- Greze acknowledges Gemini and Copilot have deeper native data access; cites Superhuman and Notion as precedents for building on open platforms: "Even Google, to build a competing product, has to benefit from the entire ecosystem being open" — [Fortune](https://fortune.com/2026/06/03/towns-ai-assistants-andreessen-horowitz-forerunner-55-million/)
- vs ChatGPT: "you use it on day one without connecting it to any of your data" — [Platformer](https://www.platformer.news/town-interview-jean-denis-greze-assistants/)
- Third-party framing: Lindy is a set-it-up-yourself assistant/workflow builder pushing autonomous action; Town is an ambient chief of staff with routines and briefings — [usecarly](https://www.usecarly.com/blog/lindy-vs-town/); [Sacra](https://sacra.com/chat/h/81e17283-30f3-4814-8194-d93bd546bfc8/). Fyxer "never sends"; Town, Lindy, Superhuman hold drafts for approval; entry prices listed as Town Pro $59, Fyxer Pro $49, Lindy $29.99, Superhuman Go Pro $15 — [eesel.ai](https://www.eesel.ai/blog/town-ai-alternatives) (vendor-adjacent content, verify)
- Interview title framing: "Competing with OpenAI and Meta for your inbox" — [YouTube](https://www.youtube.com/watch?v=ER7iIvMDEsw)

### Inferences
- Town's moat claim is learned personal/company context plus agent-to-agent network effects, not model capability. For a Workspace-admin agent the analogous moat is deterministic domain data (Reports activity, SKU cost) and evidence trails, which Town does not touch: Town is end-user-level, per-user OAuth, no Admin SDK.

### Gaps
- No independent head-to-head evaluation of agent quality found; comparison sources are mostly competitor or affiliate content.
