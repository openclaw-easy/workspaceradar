# Town (town.com) reception, and proven UX patterns for email-first, approval-gated AI agents

Research date: 2026-11-07. Every claim carries its source and, where the source gives one, its date.
Scope check: every Town source below refers to the AI assistant at town.com ("Townie"), CEO and co-founder
Jean-Denis Greze. It is not "AI Town", the a16z open-source simulation kit, which shows up in searches
([sentra.app](https://www.sentra.app/articles/town-ai-alternatives)).

Source-quality warning for the reader. Most long-form Town "reviews" come from publishers with an interest:
Saner.AI, alfred_, Serif and Carly sell competing assistants; MakerStack discloses paid placements; the JatGPT
Substack uses a referral link; eesel sells AI agents. Independent community discussion (Reddit, HN, G2) was
almost absent in my searches. Treat the praise and the criticism below accordingly.

---

## 1. What real users and observers praise, criticise and ask for about Town

### Takeaway
Town (public launch June 2026, $108M Series B at >$1B on 2026-10-19) is received as a well-made, proactive
"chief of staff" whose strongest points are zero-setup learning from your sent mail, background routines and a
visible, editable memory (Wiki); the recurring criticism is unpredictable credit-based cost, broad standing
access to the inbox (prompt-injection exposure), single-user design that is weak for teams, and a thin
independent review footprint. I found no public report of Town taking a wrong action; users keep approvals on
("draft only, never send").

### Cited Findings

**Company and timeline**
- Town launched publicly in June 2026 with a $55M Series A; on 2026-10-19 it announced a $108M Series B at a
  valuation above $1B, co-led by Forerunner and Menlo, with a16z and First Round participating. Claims: seven-figure
  ARR "within weeks of launch", paying customers up 4x and paying teams up 9x since July. No user count or usage
  statistics (approvals, routines) are given. — [Town press release, 2026-10-19](https://www.town.com/press/series-b)
- CEO quote: "Each Townie learns how its person works so it can take on their core work." — [Town press release, 2026-10-19](https://www.town.com/press/series-b)
- Homepage promise: "By default, your Townie asks before anything important goes out." SOC 2 Type 2; hosted in
  the US on Convex and AWS; nothing you connect trains a model by default. — [town.com, fetched 2026-11-07](https://www.town.com/)
- Town 2.0 shipped 2026-09-30 per one reviewer — [Cascade Insights, updated 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)

**Praise**
- Product Hunt: 150 points, #10 of the day, 0 formal reviews; maker Tony Vincent calls it his third attempt at
  the idea (after Navigator, 2019, and a Google project). Comment by Jack Smith: "Town is SENSATIONAL. by far the
  best product launch that i've seen in this category". — [Product Hunt, launched 2026](https://www.producthunt.com/products/town)
  (Note: the press release names only Greze as co-founder; Vincent's role beyond "maker" is unconfirmed.)
- Customer quote on the homepage: "Town completely eliminated the step of teaching it how I work." (Athena Shiravi, Avra) — [town.com](https://www.town.com/)
- X posts collected by eesel: Moin Nadeem, "I think Town is the only reason I stay on top of my email inbox";
  swyx said it "had just organically spread to @liamcbride and the rest of our team"; Todd Jackson (First Round,
  an investor) said 93% of the firm uses it. eesel itself notes these are largely friendly voices and that "no
  critical post had been written yet". — [eesel review, edited 2026-10-07](https://www.eesel.ai/blog/town-ai-review)
  (X links cited there: [moinnadeem](https://x.com/moinnadeem/status/2062186000177381772), [swyx](https://x.com/swyx/status/2062273937732775944), [tjack](https://x.com/tjack/status/2062184518774370659))
- Four-month user (UK): "As soon as it had access to my email, it suggested things I might want to automate";
  the out-of-box brief was "decent (not perfect)" with zero context; personalised setup "is where the real value
  lives"; entry price is "no brainer pricing for what you get". — [JatGPT Substack, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)
- B2B reviewer: "That background mode is the main reason to buy it"; "The 2.0 redesign makes delegation a
  one-sentence habit"; usability 4.5/5, power 3.5/5. — [Cascade Insights, 2026-08-05, updated 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- Score 7.1/10, "A well-executed AI chief-of-staff assistant with strong day-one onboarding and deep
  integrations." — [MakerStack, 2026-06-03 (discloses paid placements)](https://makerstack.co/reviews/town-review/)
- eesel lists as pros: transparent memory (read, edit, comment on the Wiki; a "Recent Updates" view), careful
  defaults ("Auto-inbox drafts wait for review, auto-archive is off, and missing details become placeholders
  rather than guesses"). — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review)
- App Store: 4.6 stars from 25 ratings (small sample). One App Store reviewer (quoted by a competitor): "the first
  one that genuinely runs my day instead of just chatting about it". — [App Store](https://apps.apple.com/us/app/town-assistant/id6759411716); [Saner.AI, 2026-08-01](https://www.saner.ai/blogs/town-review)

**Criticism**
- Cost predictability is the most repeated complaint: credit-based, overage billed per credit (from $0.044 on Pro
  to $0.030 on Team Plus), and no published per-action credit cost, so "You can't price a routine before running
  it". Mitigations Town ships: overage cap defaults to $0, a live usage tally, an "Optimize credit usage" button. —
  [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review); [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- The four-month user ran out of credits in month one and advises: "Turn off the 'suggest workflow improvements'
  feature; this eats your credits for no reason." She cut the custom brief to weekdays to save credits. —
  [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)
- The morning brief "wasn't always up to date" when news happened outside her inbox. — [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)
- Mac app "was kinda buggy for document editing" (Bryce Johnson). — [Product Hunt](https://www.producthunt.com/products/town)
- Proactivity worries on Product Hunt: Dhanishta Likhar asked "how does town decide when to act on something it
  picked up vs just filing it away?"; the maker replied it does "a surprisingly great job here OOTB, but there's
  room for improvement." Samyak Sanklecha questioned usefulness "weeks later when priorities have changed". —
  [Product Hunt](https://www.producthunt.com/products/town)
- Security/governance gaps for a buyer: "We could not confirm SCIM provisioning, granular role-based permissions,
  or exportable audit logs"; org-wide no-training only in a negotiated Enterprise agreement, "For a security
  reviewer, that is a real gap." Advice: "Keep approvals on for anything that leaves the building." — [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- Team fit: built around one person; pooled team credits with no per-member limits, so one heavy user can drain
  the pool; Starter allows only two custom routines at most once a day; no refunds. — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review)
- Broad standing access and prompt-injection exposure; cloud-only, no self-hosting; learned context does not
  carry over if you switch tools (lock-in). — [Saner.AI (competitor), 2026-08-01](https://www.saner.ai/blogs/town-review)
- Competitor claims: WhatsApp and Telegram are "inbound only"; finding threads you are waiting on is "Not a
  published feature". — [alfred_ vs Town (competitor), updated 2026-10-28](https://get-alfred.ai/blog/alfred-vs-town)

**Requests / wishes**
- Read-only access to Slack communities ("would unlock the opportunities brief in a big way"); a UK App Store
  release; earlier WhatsApp hookup. — [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)
- Mapping to existing Gmail labels (asked on Product Hunt; maker: "just ask your Townie"); separate work and
  personal accounts; a free tier to test first (answer: 14-day trial, no card). — [Product Hunt](https://www.producthunt.com/products/town)

**How users configure trust in practice**
- "I have mine set to draft only, never send." The user also relies on Town's Wiki "you can review to make sure
  what it thinks it knows about you is accurate." — [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)
- Her routine stack: a 5:30am morning brief (schedule, highlights, flagged deadlines); an evening check-in email
  Sunday–Thursday that she answers by voice-to-text; an "opportunities" brief Mon/Wed/Fri; optional deadline
  radar, "waiting on" follow-ups, end-of-week recap. — [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)

### Inferences
- What reads as "impressive" is (a) value before configuration (it proposes automations from the mailbox on day
  one) and (b) work happening in the background on a schedule. Both map directly onto Radar's "scan after connect,
  number immediately" wedge.
- What reads as "helpful" in daily use is a short, recurring brief the user can answer in a reply (the evening
  check-in answered by voice-to-text is a reply-by-email loop in practice).
- The trust problem is handled culturally by users turning autonomy down, not by Town being shown to misbehave.
  The absence of "it did something wrong" stories is partly because the default is approval-required.
- Cost anxiety comes from opaque metering of agent work. Radar's flat pricing avoids this; it is worth saying so.
- Admin/security buyers (Radar's audience) ask for exportable audit logs and role controls first; Town is
  criticised for not confirming them. Radar's `action_evidence` is a direct answer to that criticism.

### Gaps
- No Reddit threads, no G2/Capterra listings, an empty Trustpilot page, and zero HN Algolia hits for
  "town.com townie" (searched 2026-11-07). Independent negative user reports are essentially absent; eesel
  reached the same conclusion on 2026-10-07.
- No YouTube or LinkedIn review was found in my searches; I did not search those platforms directly.
- No mainstream press (TechCrunch, Verge) coverage surfaced in search.
- No public account of a Town wrong action, mistaken send, or email-volume complaint was found.
- Conflict: eesel says the Wiki is "refreshed nightly"; Town's own Context & Memory docs say background updates
  "aren't guaranteed to finish by the next day" ([Town docs](https://www.town.com/docs/features/context-and-memory)).
- Pricing varies across sources (Free/$15/$49–59/$99/$199); check town.com/docs/billing/plans for current figures.

---

## 2. Catalogue of proven design patterns (Town and comparable agents)

### Takeaway
The patterns that recur across shipped products are: a short, fixed-section brief that reports only material
changes; approvals as cards with a small closed set of choices (approve once / reject / approve and widen scope),
reachable from email, chat or push, with bulk "approve all" behind a confirmation; replies matched to a thread by a
token in the Reply-To address with quoted text stripped; a split between private/reversible actions (run now,
with undo) and actions others see (ask first); per-tool permission overrides; a memory page the user can read,
edit and delete, which explicitly does not change permissions; and a per-action log recording what, when, why,
trigger and result. Town 2.0 is a worked example of a dashboard product turned into "one main chat".

### Cited Findings

**2a. Briefing / digest emails**
- Town Morning Briefing has four fixed sections in order: Schedule (linked to calendar events); Emails ("only
  urgent unread" items needing a response today, most days "0-3 emails"); Updates (only material changes,
  "tracks the last 7 days to avoid repeats"); Audio version (on by default). Stated goal: "high signal, not
  comprehensive coverage." Time configurable 5–9am (default 5am), daily or weekdays only, suggested "30-60
  minutes before you start work"; delivery Email, Push, or both (default both); a "Run" button delivers it
  immediately. — [Town docs, Morning Briefing, fetched 2026-11-07](https://www.town.com/docs/routines/stock-routines/morning-briefing)
- Town's Free plan gets a weekly briefing only; paid plans get daily. — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review); [alfred_ vs Town, 2026-10-28](https://get-alfred.ai/blog/alfred-vs-town)
- Town also ships a "Daily Work Summary" stock routine (an activity recap) and a pre-meeting brief sent before
  each external call "without a prompt". — [Town docs index](https://www.town.com/docs); [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- alfred_ sends a morning brief by email or text on every plan: what needs you, upcoming meetings, tasks due. — [alfred_ vs Town, 2026-10-28](https://get-alfred.ai/blog/alfred-vs-town)
- Observed failure: a brief built only from the inbox goes stale for events outside it. — [JatGPT, 2026-10-15](https://jatgpt.substack.com/p/town-ai-assistant-guide)

**2b. Approving actions (email, chat, buttons, signed links, reply "yes")**
- Town approval card buttons: "Allow" (approve once), "Reject" (skip), "Switch to auto mode" (approve and switch
  the thread to auto). A card shows the requesting routine, the proposed action, the routine's reasoning, and
  options to approve at different scopes. Requests appear in the chat, on a Notifications page, and on a channel
  chosen under Settings → Notifications. — [Town docs, Modes & Approvals, fetched 2026-11-07](https://www.town.com/docs/safety/modes-approvals)
- Town backlog actions: "Allow all / Approve all" runs each pending action once without changing permissions (and
  skips replies to other people's assistants); "Reject all" cancels and "Waiting routines continue without
  them"; "Dismiss all" clears notifications only, requests stay pending. "Each asks for confirmation and can't be
  undone." — [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Town modes doc (per a search snippet) warns that approval gates only help if someone reviews the queue, so it
  should not be left to pile up, and recommends approval-required for email sends because sent emails can't be
  unsent. — [Town docs (search result; the URL /docs/reference/modes now returns 404)](https://www.town.com/docs/reference/modes)
- alfred_ approval by text reply: cards end with "reply 1 to approve, 2 to change, or 3 to cancel"; "Yes" and
  "send it" also count as approval; "A 'yes' that includes a change counts as a change." Bulk actions (by sender,
  by search, or more than 25 emails) ask first and show the count. — [alfred_ docs, Approvals (undated)](https://get-alfred.ai/docs/trust/approvals)
- alfred_ sends a reply from your address only after a 👍 on the reply it shows you. — [alfred_ vs Town, 2026-10-28](https://get-alfred.ai/blog/alfred-vs-town)
- Lindy: an "Ask for Confirmation" toggle per action; the agent runs up to that action, pauses, and "you then get
  an email asking you to approve the action"; also a Gmail draft mode. — [Lindy docs, Human in the loop](https://docs.lindy.ai/testing/human-in-the-loop)
- Zapier Human in the Loop: the run pauses; the notification (email, Slack) contains a link to a page with a
  labelled approve button; a Zap waits "until it's approved or the approval request expires" (duration not
  documented). — [Zapier help](https://help.zapier.com/hc/en-us/articles/38731463206029/)
- n8n Gmail "Send and wait for approval": approval buttons in the email, "Approve Only" (default) or "Approve and
  Disapprove"; known failures: clicking Approve showed "No action required" on n8n Cloud (GitHub issue #22483),
  and buttons rendered with no real hyperlink. — [n8n docs](https://n8n-docs.teamlab.info/integrations/builtin/app-nodes/n8n-nodes-base.gmail/message-operations/); [n8n community](https://community.n8n.io/t/send-message-and-wait-for-response-in-gmail-not-working-no-action-required/228113); [n8n community](https://community.n8n.io/t/issue-with-send-and-wait-for-approval-with-send-email-buttons-not-clickable-in-approval-email-human-in-the-loop-issue/112100)
- Microsoft Copilot Studio multistage approvals (public preview May 2025; GA announced for 2025-10-15, while
  Learn still labels it preview — conflict): approvals are actionable inside Outlook only when sent from the
  standard account, not for guest users, approvers must be in-tenant; "AI approval" stages can be mixed with human
  stages. — [Microsoft Learn](https://learn.microsoft.com/microsoft-copilot-studio/flows-advanced-approvals); [Message Center MC1153440](https://www.itelio.com/en/microsoft-message-center/mc1153440)
- Google Workspace Studio (Gemini flows): admin chooses "Always" (approve each step), "Let user decide" (approve
  once, approve permanently, or deny) or "Never", applied to steps that share data externally; the same help page
  says "Let user decide" currently behaves like "Always" (conflict with another page that says it is the
  default). Admins also get an agent access dashboard to suspend all flows or revoke individual OAuth scopes for a
  flow. — [Google Workspace admin help](https://knowledge.workspace.google.com/admin/studio/require-user-approval-for-external-studio-flows?hl=en); [Workspace Updates, 2026-08-17](https://workspaceupdates.googleblog.com/2026/08/new-enterprise-security-controls-for-Workspace-Studio-enable-expanded-collaboration-use-cases.html)
- LangChain "ambient agents" (2025-01-14) defines three human-in-the-loop patterns: Notify ("let the user know
  some event is important, but not take any actions"), Question ("ask the user a question to help unblock the
  agent"), Review ("review an action the agent wants to take", where the user can approve, edit, or give
  feedback). They moved approvals out of Slack into a dedicated "agent inbox" because Slack notifications were
  easy to lose. — [LangChain blog, 2025-01-14](https://www.langchain.com/blog/introducing-ambient-agents)

**2c. Replying to an agent by email (threading and parsing)**
- Town: email the Townie's own address from any client, forward a thread, or CC it; it replies in the same
  thread; drafted replies land as drafts in your own Gmail/Outlook and are not sent automatically; you can create
  or change a routine by email and "It confirms what it changed by email". CC'd replies carry a "reply STOP"
  footer; replying STOP ends its involvement in that thread. — [Town docs, Email, fetched 2026-11-07](https://www.town.com/docs/using-town/email)
- Town: "Your Townie only works for you, even on a group thread"; "permission settings apply wherever you
  message from"; for SMS, only messages from your verified phone number reach your Townie. Sender verification
  for the email channel is not documented. — [Town docs, Reaching your Townie](https://www.town.com/docs/getting-started/reaching-your-townie)
- Town thread modes: Auto (anyone in the thread can ask), Balanced (only you can make requests; asks only for
  potentially unsafe ones), Strict (only you; asks before sending, changing or sharing anything). Separate
  defaults for solo threads, group threads you start, and group threads where everyone is a Trusted contact. —
  [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Reply-token pattern (GitLab, documented): Reply-To carries a per-notification "reply key", also put in the
  References header; incoming mail is searched for the key across To, References, Delivered-To, Envelope-To,
  X-Envelope-To and Received. — [GitLab docs, Reply by email](https://docs.GitLab.com/ee/administration/reply_by_email.html)
- Forgejo: reply address `forgejo+TOKEN@example.com` matches a reply to its issue; quoted lines starting with ">"
  are stripped before posting. — [Forgejo docs](https://forgejo.org/docs/latest/user/incoming/)
- A GitLab design discussion notes GitHub uses `reply+<token>@reply.github.com`, and argues a Reply-To token is
  safer than one in the subject/body because the Reply-To is not carried along when the email is forwarded. —
  [GitLab issue 1360](https://gitlab.com/gitlab-org/gitlab-ce/issues/1360)

**2d. Confirming what was understood before acting**
- Town confirms routine changes made by email with an email describing what it changed. — [Town docs, Email](https://www.town.com/docs/using-town/email)
- alfred_: "yes" plus a change is treated as a change request, not an approval (disambiguation rule). — [alfred_ docs](https://get-alfred.ai/docs/trust/approvals)
- Town Auto-inbox: missing details become placeholders rather than guesses. — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review)
- Town Front integration: send, draft, assign, tag, status change and comment each need approval every time,
  even inside routines. — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review)

**2e. Autonomy levels that grow with trust**
- Town routine execution modes: Auto, or Human in the Loop ("Reading and private changes, like labels,
  archiving, and drafts, run immediately. Actions others would see ... wait for approval."). Per-tool overrides:
  Auto (follow default) / "Ask each time" / "Always allow". "Always allow means no approval prompt." Team Routines
  always run in auto mode. The "Switch to auto mode" button on an approval card is the in-context trust ramp. —
  [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Town recommendation: start new routines with "Ask each time" on tools that contact people, keep sensitive
  operations on Human in the Loop, enable only tools a routine needs, review run logs. — [Town docs, Security](https://www.town.com/docs/safety/security)
- Trusted-contacts list: the Townie may email listed people directly only if a routine assigned to that list is
  set to "Always allow"; built-in routines cannot be assigned to a list. — [Town docs, Email](https://www.town.com/docs/using-town/email)
- alfred_ splits by reversibility and blast radius: archive/move/label a few named emails happens right away with
  an undo; anything by sender/search or over 25 emails asks first with the count. — [alfred_ docs](https://get-alfred.ai/docs/trust/approvals)
- Academic framing: five levels by user role — Operator, Collaborator, Consultant, Approver (agent works alone
  and asks for sign-off in high-risk or predefined situations), Observer; the authors argue autonomy should be a
  deliberate design choice, not a by-product of capability. — [Feng, McDonald, Zhang, "Levels of Autonomy for AI Agents", arXiv 2506.12469, 2025](https://arxiv.org/html/2506.12469v2)
- Fyxer never sends without approval (drafts only); learns tone from the sent folder; criticised for drafts
  that "still require heavy rewriting" (competitor-sourced). — [Fyxer help](https://intercom.help/fyxerai-helpcenter/en/articles/10968437-what-is-fyxer-ai); [Serif (competitor)](https://www.serif.ai/blog/what-are-the-best-fyxer-ai-alternatives-in-2026)

**2f. Memory the user can see and edit**
- Town Wiki: who you are, communication style, preferences, notes on people; "see what your Townie knows and
  where it came from"; edit any section or ask the Townie to change it. Global memories at
  town.com/about-you/memories; routine-specific memories on each routine's Memories tab; ask "What memories do
  you have saved?"; ask it to forget. Background cleanup merges duplicates and retires outdated facts, but
  explicit instructions are protected. Key principles: "Your Wiki is background about you, not a list of
  orders"; "Memories don't change approval or permission settings"; a mid-chat correction only helps that
  conversation unless you ask it to remember. — [Town docs, Context & Memory, fetched 2026-11-07](https://www.town.com/docs/features/context-and-memory)
- Wiki reading, editing and nightly upkeep consume no credits; a "Recent Updates" view shows changes. — [eesel, 2026-10-07](https://www.eesel.ai/blog/town-ai-review)

**2g. Activity logs and undo**
- Town logs each action with what happened, when, why, what triggered it, and the result. — [Town docs, Security](https://www.town.com/docs/safety/security)
- Town 2.0 shows "short progress updates instead of every step" — results first, detail on demand. — [Town docs, The new Town, updated 2026-11-06](https://www.town.com/docs/getting-started/the-new-town)
- alfred_: low-risk inbox actions run immediately "with an undo"; coordinator actions are logged and the teammate
  can see the log; "A sent email can't be unsent." — [alfred_ docs](https://get-alfred.ai/docs/trust/approvals)
- Bulk approvals are irreversible in Town ("can't be undone"), so they sit behind a confirmation. — [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Buyer criticism: no confirmed exportable audit log for Town. — [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)

**2h. Turning a dashboard product into a conversational one**
- Town 2.0: "Town now works like messaging"; it opens on "One main chat" instead of a feature-first layout;
  "Tasks are now threads" (research, planning and longer projects each get their own); email, text and Slack
  conversations appear as threads; "Archiving replaces the old checkbox"; pinned threads give a task-like list. —
  [Town docs, The new Town, updated 2026-11-06](https://www.town.com/docs/getting-started/the-new-town)
- Reviewer response to the 2.0 redesign: "makes delegation a one-sentence habit". — [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- Town: a Townie can move a task into its own thread that "keeps running while you move on". — [Cascade, 2026-10-02](https://www.cascadeinsights.com/a-market-researchers-review-town/)
- Town lets users create routines by describing them in plain language (web or email), then attach a trigger
  or schedule. — [Town docs index](https://www.town.com/docs)

### Inferences (for Radar)
- Briefing: keep fixed sections, cap the "needs you" list (Town's "0-3"), report only changes since last week,
  and suppress repeats over a window. Radar's weekly cadence matches Town's free-tier weekly brief.
- Email approval: never let a plain GET on an emailed link execute a licence change (see §3 on scanners).
  Use the email link to open a confirmation page with a POST button, or accept a reply from the verified admin.
  A numbered reply grammar (alfred_'s 1/2/3) plus the rule "yes with any other words = not an approval, ask
  again" gives a closed, auditable set of intents.
- Map replies to proposals with a per-proposal token in Reply-To (GitHub/GitLab pattern), strip quoted text
  (Forgejo), and confirm back by email what was understood and done (Town's routine-change confirmation).
- Town's split "private changes run, things others see wait" does not transfer: a licence release changes
  billing and a user's access, so for Radar every write stays in the "ask" class; autonomy can grow only in
  read/notify behaviour or via an explicit, per-action-type "Always allow" the admin opts into, never by default.
- Approve-all must be a confirmed action listing the count and euro total; "Dismiss" must never approve.
- Memory page: adopt Town's two rules verbatim in spirit — memory is background, not orders; memory never
  changes permissions.
- The log record Town keeps (what/when/why/trigger/result) is a subset of what Radar's `action_evidence`
  already stores (Google request and response verbatim); exporting it answers the audit-log criticism Town gets.
- For the conversation step, Town 2.0's shape (one main chat, work items as threads, short progress updates,
  results first) is the closest shipped precedent for converting Home/Activity into a conversational surface.

### Gaps
- I could not confirm whether Town lets users approve by replying to an email; its docs list approval buttons in
  the app and "your chosen channel" without describing email reply approval.
- I found no documented expiry window for approval requests at Town, Zapier or n8n.
- Undo windows for Town actions are not documented; alfred_'s undo window is not stated.
- Martin, Ema, Relevance AI, Superhuman's agent features and Shortwave were not covered with primary docs: Shortwave
  search returned no official confirmation/undo documentation (only a Product Hunt anecdote of the assistant
  claiming it could archive by sender, then refusing — [Product Hunt reviewer](https://www.producthunt.com/@carter_foxgrover1/reviews)).
- No IT-admin agent with an email-approval flow for licence or user changes was found in this pass; Google
  Workspace Studio's admin approval controls and agent access dashboard are the closest.

---

## 3. Known failure modes and safety lessons for email-driven agents

### Takeaway
Prompt injection via inbound email is real and has hit shipped products (Microsoft 365 Copilot "EchoLeak",
CVE-2025-32711, CVSS 9.3; Superhuman AI, January 2026). The consensus mitigations are structural, not filters:
avoid combining untrusted input, private data and outbound action in one autonomous session (Willison's lethal
trifecta, Meta's Rule of Two), plan actions before reading untrusted content, and require human approval where
all three are present. For replies and links, the practical lessons are: SPF/DKIM/DMARC do not validate the
Reply-To or display name, threads can be hijacked with forged headers, and email security scanners pre-click
links and consume one-time tokens.

### Cited Findings
- Lethal trifecta: an agent with access to private data, exposure to untrusted content, and a way to communicate
  externally can be steered to exfiltrate data. — [Simon Willison, 2025-06-16](https://simonwillison.net/2025/Jun/16/the-lethal-trifecta/)
- Agents Rule of Two (Meta, endorsed by Willison 2025-11-02): within a session an agent should satisfy no more
  than two of [A] processes untrustworthy inputs, [B] has access to sensitive systems or private data, [C] can
  change state or communicate externally; if all three are needed it "should not be permitted to operate
  autonomously and at a minimum requires supervision --- via human-in-the-loop approval or another reliable means
  of validation". Willison: "the best practical advice for building secure LLM-powered agent systems today", and
  he warns that untrusted input plus state change alone can still cause harm. — [Simon Willison, 2025-11-02](https://simonwillison.net/2025/Nov/2/new-prompt-injection-papers/)
- Six design patterns (Action-Selector, Plan-Then-Execute, LLM Map-Reduce, Dual LLM, Code-Then-Execute,
  Context-Minimization). Email example of Plan-Then-Execute: "send today's schedule to my boss" — calendar output
  can change the email body but not the recipient. — [Simon Willison, 2025-06-13](https://simonwillison.net/2025/Jun/13/prompt-injection-design-patterns/)
- EchoLeak: a crafted email exfiltrated data from Microsoft 365 Copilot with no user click; it evaded Microsoft's
  XPIA classifier by phrasing instructions as if to a human, bypassed link redaction and used a CSP-allowed
  Microsoft domain; fixed server-side (May 2025). — [The Hacker News, 2025-06](https://thehackernews.com/2025/06/zero-click-ai-vulnerability-exposes.html); [arXiv 2509.10540, 2025-09](https://arxiv.org/html/2509.10540v1)
- Superhuman AI: an unopened email with hidden instructions made the AI build a URL to an attacker's Google Form
  containing email data and render it as an image; partial contents of over 40 emails leaked in one response;
  fixed promptly after disclosure. — [PromptArmor, 2026-01](https://promptarmor.com/resources/superhuman-ai-exfiltrates-emails); [Willison link post](https://simonwillison.net/b/9242)
- Town's own controls: treats incoming email, emails to the Townie, group threads, recordings, handoffs from other
  assistants and webhook payloads as data, not instructions; flags "unsafe combinations" when saving a routine;
  "Always allow safe actions" auto-approves only tools that cannot share data externally; blocks saving prompts
  with instruction-override or exfiltration phrasing; caps email recipients at 50 with optional domain
  allow-listing; checks account IDs against connected accounts. — [Town docs, Security](https://www.town.com/docs/safety/security)
- Town scheduling trap: booking a meeting uses "Commit Scheduling Session", not "Create Calendar Event", so
  restricting one tool does not stop invites sent by the other — permissions keyed to tool names can miss
  equivalent actions. — [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Spoofed replies: SPF, DKIM and DMARC "don't validate the visible display name or the Reply-To address" (real
  DocuSign-authenticated mail with a lookalike Reply-To). — [IRONSCALES threat intel](https://ironscales.com/threat-intelligence/genuine-docusign-link-reply-to-trap-unauthenticated-domain)
- Thread hijacking: forged In-Reply-To/References can insert a message into an existing thread; mitigation is a
  per-thread HMAC checked on every reply. — [mails.ai](https://mails.ai/blog/securing-agent-email-inbox-against-spoofing)
- One personal-agent setup checks that the DKIM signing domain (header.d) matches the sender's expected provider
  rather than accepting any pass. — [lobster.shahine.com](https://lobster.shahine.com/security/email-authentication/)
- AgentMail drops inbound messages failing SPF or DKIM, or failing DMARC under an enforcing policy. — [AgentMail docs](https://agentmail.to/docs/knowledge-base/inbound-emails-missing)
- Email security scanners (e.g. Outlook Safe Links, Mimecast) fetch links in inbound mail and can consume
  one-time tokens before the human clicks; mitigations: a confirmation page with a button (scanners do not press
  buttons), scanner detection, or a code instead of a link. — [Stytch docs](https://stytch.com/docs/multi-tenant-auth/authentication/magic-links/overview.md); [Descope docs](https://docs.descope.com/conditions/email-scanner); [GuardLayer](https://www.guardlayer.io/blog/supabase-otp-expired-email-link)
- The same scanner behaviour is flagged for Zapier-style emailed approve links ("can register as a click on
  approve"); suggested fix is a confirmation page. — [summary of a third-party blog via search](https://sagnikbhattacharya.com/blog/human-approval-steps-ai-automations)
- Forwarding: tokens in subject or body leak when the email is forwarded; Reply-To tokens are not carried along.
  — [GitLab issue 1360](https://gitlab.com/gitlab-org/gitlab-ce/issues/1360)
- Group threads: Town restricts who may instruct the Townie in Balanced/Strict threads ("Only you can make
  requests") and offers a STOP reply to end its involvement. — [Town docs, Modes & Approvals](https://www.town.com/docs/safety/modes-approvals); [Town docs, Email](https://www.town.com/docs/using-town/email)
- Microsoft limits actionable approval emails to the standard sender, no guest users, in-tenant approvers. — [Microsoft Learn](https://learn.microsoft.com/microsoft-copilot-studio/flows-advanced-approvals)

### Inferences (for Radar)
- Radar's email-reply step creates the full Rule-of-Two triple ([A] inbound email, [B] directory data, [C] Google
  writes). The rule says: keep a human approval in the loop for every write, and never let text in an email
  choose which action runs. Concretely: a reply may only select among proposals Radar already created
  (Action-Selector / Plan-Then-Execute); the model may classify intent but cannot introduce a new target.
- Accept a reply as an approval only when: it arrives at the per-proposal Reply-To token address; the From
  address is the connected admin; DKIM passes with header.d aligned to the admin's domain (Google Workspace signs
  its own domains); DMARC passes; the proposal is still open and fresh. Anything else gets a reply pointing to the
  web confirmation page, not an action.
- Radar's own briefing email must not render remote images or links built from model output, the exfiltration
  channel in both EchoLeak and the Superhuman case.
- Treat reply-all and forwards defensively: other recipients in the thread are never authorised, and a forwarded
  briefing must not carry an approval capability in its body (put tokens in Reply-To only).
- Every emailed "Approve" link should land on a page requiring an explicit POST, so scanner prefetch cannot
  release a licence.

### Gaps
- No public incident of an approval-gated agent executing an unwanted change via a spoofed or ambiguous email
  reply was found; the reply-spoofing evidence comes from general email-security writing, not agent incidents.
- OWASP LLM Top 10 (LLM01 prompt injection, LLM06 excessive agency) was not fetched in this pass; cite it from
  the OWASP site directly if needed.
- The mails.ai and lobster.shahine.com recommendations were read via search summaries, not full fetches.
- Zapier's approval link expiry and scanner handling are undocumented in what I found.
