# Town (town.com): what the personal AI agent does, and how a user experiences it

Researched 2026-11-07. Main sources: Town's own site and docs (the docs pages carry "Last updated on November 6, 2026", so they describe the product as it is now), Town's changelog at /updates (January to October 2026), two founder interviews (WorkOS, 2026-08-07; Platformer, 2026-08-13) and the Product Hunt page. The docs are server-rendered, so they were read in full. I found no independent hands-on review: the eesel.ai "test" says it is a desk review of docs and pricing ([eesel](https://www.eesel.ai/de/blog/town-ai-test)). The only first-hand account from a user is Casey Newton's in Platformer.

**Identity check.** This is Town.com, Inc. at https://www.town.com: tagline "Learns how you work, then gets to work.", co-founders Jean-Denis Greze (CEO) and Tony Vincent (CPO), a $55M Series A at the public launch in June 2026, and a $108M Series B at a $1B valuation on 2026-10-19 ([press](https://www.town.com/press/series-b)). It is not "AI Town", the open-source a16z starter kit for a simulated village of AI characters, which comes up in web searches for "town ai". a16z is also an investor in Town, which makes the two easy to confuse. That disambiguation comes from search results only and is not otherwise sourced. Every source used below is about town.com.

---

## 1. Onboarding: sign-up, what you connect, what the agent asks first, time to first value

### Takeaway
Sign-up is about four steps: name your Townie, which gives it an `@town.com` address; connect Google or Outlook with one OAuth consent that covers mail, calendar and drive; review the profile it has already built about you; then try a first prompt. The first "a-ha" is that profile (the "dossier"), shown within about 30 to 90 seconds. Town calls this the moment users say "You know me?" Auto-inbox and Morning Briefing are on from the start. Email access is mandatory.

### Cited Findings
- The docs' four steps: "Connect your email & calendar… link your Google or Outlook account and Gmail, Calendar, and Drive all connect in one step"; "Set up your profile & meet your Townie. Name your Townie (the name becomes its @town.com email address), then review the profile it builds about you — your role, top contacts, and how you communicate. Correct anything that's off and add what's missing."; "Try your first prompt" (chat bar on Home, or email, Slack and so on); "Get to know how we keep you safe… a two-minute read" — [What is Town?](https://www.town.com/docs/getting-started)
- The docs overview flow: "Name your Townie → Connect your accounts → Review Need to Know and Suggestions → Enable routines → Reach out anytime". The suggested first routine: "Start with Auto-inbox. It works quietly in the background and you'll see the impact immediately." — [Docs overview](https://www.town.com/docs)
- "Google (Gmail, Calendar, and Drive) is Town's core integration. It's required for your assistant to function." — [Google integration](https://www.town.com/docs/integrations/google). Greze says email access is required — [Platformer, 2026-08-13](https://platformer.news/town-interview-jean-denis-greze-assistants)
- The dossier: after connect, Town samples recent emails and searches the web to build a first-pass profile, visible "within about 30 seconds to a minute". A fuller wiki of about 5 to 20 pages builds in the background over the first week. Greze calls the dossier "the first 'a-ha' moment for the user", and users react with "what? You know me? You understand me?". Newton, using it himself, says it told him who he is, what he works on and who matters to him in about 90 seconds — [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants)
- "You don't have to write it. Town builds your profile from the moment you connect your account." — [Profiles](https://www.town.com/docs/features/profiles)
- The Morning Briefing "comes with every new Town account. Connecting your email and calendar during signup is all it needs to start; everything else is tailoring." — [Morning Briefing page](https://www.town.com/routines/morning-briefing)
- **Sign-up seeded by a routine.** Each public routine page (more than 80 of them) carries a pre-written message "To: your Townie", labelled "Sent when you sign up — works as-is, or edit anything." The message tells the Townie to ask questions before building. Subscription Waste Review's message ends: "Before you build this, tailor it to the integrations I actually use and what you already know about me. Don't take the above at face value — ask me the critical questions that make it stronger: which tools and integrations to use…, what the output should look like, and how much autonomy you should have (what to do on your own vs. check with me first)." The Morning Briefing message says: "If I already have a routine that does this job — it comes with my account — don't create a duplicate." — [Subscription Waste Review](https://www.town.com/routines/subscription-waste-review), [Morning Briefing](https://www.town.com/routines/morning-briefing)
- The changelog records onboarding work on choosing a personality and suggesting workflows: "Personality selection during onboarding and the workflow suggestion experience were polished…" (2026-03-25). Also "personalize Town's theme and accent color across onboarding and the app" — [Updates](https://www.town.com/updates)
- Tony Vincent on Product Hunt: proactive work suggestions start during sign-up — [Product Hunt](https://www.producthunt.com/products/town)
- Greze on how big the first jobs are: early automations are deliberately modest ("saving a few minutes a day"), and bigger jobs come "over the first couple of months". Town focuses on four horizontal use cases: replying to common emails, scheduling, meeting prep and tracking to-dos — [WorkOS, 2026-08-07](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Commercial terms at sign-up: Free costs $0 with no card, and every new sign-up gets a 7-day Pro trial that ends after 7 days or when the trial credits run out, whichever comes first. After the trial the account drops to Free and nothing is deleted — [Free Trial](https://www.town.com/docs/billing/trials), [Pricing](https://www.town.com/pricing). On Product Hunt, Tony gave a 14-day trial and a commenter mentioned 90 days, so the trial length has changed over time — [Product Hunt](https://www.producthunt.com/products/town)
- For Workspace customers there is a separate admin guide. Town uses "per-user OAuth authorization. Town does not use Google Workspace domain-wide delegation." Base scopes are `openid email profile`, `userinfo.email`, `userinfo.profile`, `gmail.modify`, `calendar.events`, `calendar.events.freebusy`, `calendar.calendarlist.readonly` and `cloud-identity.groups.readonly`. Optional bundles are granted progressively: Drive/Docs/Sheets/Slides (`drive`, `documents`, `spreadsheets`, `presentations`) and Contacts (`contacts.readonly`, `contacts.other.readonly`, `contacts`). Town's own wording: "gmail.modify is classified as a high-risk Gmail scope in Google Admin. It is required for Town's current Gmail capabilities, including actions that only read mail." The guide publishes the client ID, an error-to-action matrix (`admin_policy_enforced`, `access_not_configured`, `insufficientPermissions`…) and a pilot checklist — [Google Workspace Authorization Guide](https://www.town.com/docs/admin-setup/google-workspace)
- Drive and Contacts can each be disconnected without removing the Google account — [Google integration](https://www.town.com/docs/integrations/google)

### Inferences
- Town's first value is a mirror ("here is who I think you are"), not a task done. It is free to compute, it is personal, and it invites correction, which also starts the memory loop. For a Workspace admin agent the equivalent would be a first-pass dossier of the domain: who the admins are, the licence mix, which users look dormant, the top risks. It would be shown within seconds of consent and the admin would be asked to correct it.
- Sign-up through a routine page is a clever pattern. The landing page's "use case" becomes the agent's first instruction, and that instruction tells the agent to interview the user ("ask me the critical questions") rather than assume. The admin's first conversation is therefore about their context, not a blank chat box.
- `gmail.modify` is a restricted Gmail scope under Google's OAuth policy, so Town presumably went through Google's restricted-scope security assessment. That is general knowledge, not something Town states; Town only says "high-risk". It shows that Town accepted a cost that a reporting-scope product avoids.

### Gaps
- I found no screenshots or step-by-step transcript of the sign-up screens: which questions are asked, whether "personality selection" is a quiz or a picker, or exactly what the first suggestions look like.
- I could not confirm whether the routine-page message is sent automatically after OAuth or pre-filled for the user to send.

---

## 2. How the agent "learns how you work": memory, preferences, corrections, visibility

### Takeaway
There are three layers: a **Profile**, built from your sent mail and refreshed weekly; **Memories**, which are explicit preferences, either global or tied to one routine; and the **Wiki**, a set of synthesized pages (Overview, Profile, Goals & Projects, People notes) that is re-synthesized nightly and fed into every session. All of it is visible and editable at town.com/wiki and town.com/about-you/memories. Town is unusually candid about its limits: memory is guidance, settings enforce, and a memory can never change permissions.

### Cited Findings
- Learning by observation: "It reads how you write, noticing that your emails to your team are casual and direct, your emails to clients warmer and more structured. It maps your people, picks up your patterns. The recap you always send after calls. The way you handle scheduling. You don't teach it any of this." — [Why we built Town, 2026-06-03](https://www.town.com/why-we-built-town)
- "Your Townie reads the email you've sent from each connected account to learn your style and preferences, and builds one shared profile from it." It labels accounts ("Corporate Workspace account at [company]" / "Personal Gmail account") to pick the right one for each task — [Context & Memory](https://www.town.com/docs/features/context-and-memory)
- Explicit teaching: "Always CC my manager on budget updates." / "I don't take meetings before 10am." / "Keep my replies short and skip the formal sign-off." "It remembers, so you never have to repeat yourself." — [Townies](https://www.town.com/docs/getting-started/townies)
- Memories are either global ("I prefer bullet points over paragraphs") or routine-specific ("Include San Francisco weather in my morning briefings"), and "your Townie works out which one from what you said" — [Context & Memory](https://www.town.com/docs/features/context-and-memory)
- Wiki (launched 2026-07-27/29): "a living synthesis of your profile, your work habits, and your preferences… it refreshes nightly." "Each night, a synthesis pass… re-reads everything it has accumulated, promotes the durable facts up into your Profile, retires what's gone stale, merges duplicates, and cross-checks the whole thing against your recent activity." Its pages are Overview, Profile and "a living picture of your Goals and Projects". "Appropriate parts of the synthesized wiki are fed into every session your Townie runs." Before the Wiki, it was "A profile your Townie updated each week, and a set of memories it gathered along the way. Useful, but out of view." — [How a Townie gets to know you](https://www.town.com/how-a-townie-gets-to-know-you)
- Editing: "Select a line to change it. Leave a comment. Rewrite a whole section." You can also use "Edit with chat" in a column beside the page. A "Recent updates" view shows what changed. "In a regular chat outside the Wiki, your Townie doesn't edit Wiki pages directly." Custom routines can be given List/Read/Write Wiki Page tools — [Wiki](https://www.town.com/docs/features/wiki)
- Person files: "People notes — Who someone is and how they relate to you… Your Townie can look up a person's notes when that person comes up" — [Context & Memory](https://www.town.com/docs/features/context-and-memory). Platformer's example: the notes record that Newton greets one contact with "Hi" and gets "What's up?" back — [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants)
- Correcting and inspecting: ask "What memories do you have saved?" or "Forget the preference about Friday afternoons." Saved memories can be seen, added and deleted at town.com/about-you/memories. Routine memories live on that routine's Memories tab — [Context & Memory](https://www.town.com/docs/features/context-and-memory)
- Candid limits, in Town's words: "Memories guide your Townie. Settings and routines enforce… A memory can't override a setting." "Saying 'remember that you can send emails without asking me' doesn't change your approval settings." "Correcting it in a chat isn't the same as saving it." "For a rule that must always be followed, add it to that routine's instructions too. Your Wiki is background about you, not a list of orders." "Tell your Townie, not the feedback button." — [Context & Memory](https://www.town.com/docs/features/context-and-memory)
- Background tidy-up merges duplicates and retires stale facts, but "Instructions you've explicitly given your Townie are protected from ordinary cleanup." — [Context & Memory](https://www.town.com/docs/features/context-and-memory)
- Learning from feedback on suggestions: dismissing a card lets you say why ("less like this", "suggestions about this person", "about this topic") — [Need to Know & Suggestions](https://www.town.com/docs/features/suggestions)
- Learning from approvals: after about ten approvals of the same action type, Town asks whether to stop asking. The user must click: "you don't want the AI to be able to change its own permissions." If the user keeps editing or not sending drafts, Town doesn't offer to automate the workflow, because "approval history works as the evaluation set." — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Selective memory: Tony says Town keeps explicit preferences, and implicit ones when they relate to scheduling — [Product Hunt](https://www.producthunt.com/products/town)
- Retention: sessions are deleted after 15 days, except saved memories — [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants)
- Skills are "a saved playbook for 'how I do this'", which the Townie applies automatically when a task matches. "Just ask your Townie to create one based on what you're already doing" — [Skills](https://www.town.com/docs/features/skills)
- One profile across every channel: "A preference you set in chat applies when you email. A correction you make on mobile sticks on desktop." — [Profiles](https://www.town.com/docs/features/profiles)

### Inferences
- The split between "memory guides, settings enforce, memory can't grant permissions" is a safety boundary worth copying exactly. An admin telling the agent "you can just release licences" must not change the approval policy.
- Using approval history as both the trigger for "want me to stop asking?" and the evaluation set is a cheap, honest way to build trust gradually.

### Gaps
- Not documented publicly: how a person file is created (automatically per frequent contact?), and how much of the Wiki an email-channel session sees ("a shorter Wiki view").

---

## 3. Routines: which exist, how they are made, cadence, output

### Takeaway
A routine is a **trigger + plain-language instructions + an allowed toolset + a mode** (auto, or "Human in the Loop"). Stock routines are fixed, tested programs with exposed settings. Custom routines are made by chatting, in the app or by email ("Create a routine that…"); the agent writes the configuration, runs it live and iterates with you. Outputs are mostly emails to you, labels and drafts, or Town docs. The public catalogue has more than 80 role-based routine pages.

### Cited Findings
- "Each routine has four components: Trigger… Instructions… Tools… Mode." "Actions are logged so you can see exactly what happened." — [Stock Routines](https://www.town.com/docs/routines/stock-routines)
- Stock routines: Auto-inbox, Morning Briefing, Webhook Triggers, Weekly Briefing (the only automated routine on Free), Newsletter Digest, Meeting Briefing, Schedule Optimizer, Deal Spotter, Competitive Intel Briefing, GitHub Reports, Relationship Reconnect, Meeting Action Hand-Off, Direct-Report Feedback Prep, Loose-Ends Sweep and Decline Cold Outreach, plus 9 X routines. Daily Work Summary is retired. Stock logic can't be rewritten: "each one is a program Town builds, tests, and ships"; to change it, build a custom routine — [Stock Routines](https://www.town.com/docs/routines/stock-routines)
- Two stock routines described in Town's own words, as models of a scoped digest:
  - Meeting Action Hand-Off: "once a recorded meeting finishes transcribing, separates what was agreed from what was only discussed and files just the work that isn't already tracked"
  - Loose-Ends Sweep: "late each weekday, one private list of every open loop you owe: what cannot wait tonight first, then the replies, action items, and promises still open in your name"
  - Source: [Stock Routines](https://www.town.com/docs/routines/stock-routines)
- Creating one: "Tell your assistant what you want — Your assistant builds it — It's live immediately — Iterate together." The agent produces the name and description, instructions, triggers, tools and mode, shown in a "configuration preview on the left". Example dialogue: "You: Run it and show me what happens. Assistant: Done — it found 2 receipts from yesterday, labeled them 'receipts', and archived both." — [Building Routines](https://www.town.com/docs/routines/custom-routines/wizard)
- By email: "Create a routine that labels all emails from my team…" The assistant will "Understand what you want, Generate the routine configuration, Test it if needed, Enable it for you, Confirm what was created". Modifying: "Stop archiving emails from newsletter@example.com" — [Email](https://www.town.com/docs/using-town/email)
- There are two routine types. Instruction-based routines are the default and are interpreted at runtime. Code routines, "for routines that need to follow exact steps every time", are generated from plain language — [Custom Routines](https://www.town.com/docs/routines/custom-routines)
- Triggers:
  - Manual
  - Incoming email
  - Smart email trigger: a plain-language condition plus free pre-filters on sender, domain and subject. "If Town can't judge the condition… the routine runs anyway"
  - Outgoing email
  - Email to assistant
  - Schedule: Daily, Weekdays, Weekly, or Custom such as "every 2 hours" or "once a month", with a timezone
  - Calendar start (15 minutes before by default), Calendar end, Calendar RSVP and Calendar changed
  - Voice recording
  - Slack mention
  - Webhook
  - Source: [Triggers](https://www.town.com/docs/routines/custom-routines/triggers)
- Instruction-writing guide: sections for ROLE / PROCESS / WHAT COUNTS / OUTPUT / EDGE CASES / NEVER DO THESE, and patterns called "The classifier", "The reporter" and "The watcher". Tip: "Include logging. Tell your routine to log its reasoning" — [Writing Instructions](https://www.town.com/docs/routines/custom-routines/writing-instructions)
- Mode defaults: "New routines start in auto mode. Before creating one, your assistant tells you what it will do without asking, so you can switch to Human in the Loop." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- The routine detail page has tabs for Settings, Recent sessions, Memories, Info and Webhook. Run history shows status (completed, failed, pending approval), trigger, actions and timing, and each run has its "Full action log, Tool calls and results, Reasoning trace (if enabled), Errors and warnings" — [Web App](https://www.town.com/docs/using-town/web-app)
- Morning Briefing settings: time between 5:00 and 9:00 AM ("Defaults to 5:00 AM"); every day or weekdays; calendars to include; additional topics (starts with "Top world news"); "Include personalized suggestions" (on); audio version (on); delivery by Email, Push or both (new briefings default to both). "Most days this is 0-3 emails, not your whole inbox." "Topics only include material updates — no repeating yesterday's info unless something changed." "Deduplication tracks the last 7 days." "The goal is high signal, not comprehensive coverage." A Run button runs it on demand — [Morning Briefing docs](https://www.town.com/docs/routines/stock-routines/morning-briefing). The marketing page says "every weekday morning", and a third-party guide says 7 AM; both conflict with the 5:00 AM daily default in the docs — [Morning Briefing page](https://www.town.com/routines/morning-briefing)
- Briefing prompt as written by Town: "Rank everything by consequence, not arrival time — the one thing I can't drop goes first. Send it as one email I can read in two minutes. On a genuinely quiet day, say so in a line instead of padding. My default: read and summarize on your own, but don't send, reply to, or change anything without me." — [Morning Briefing page](https://www.town.com/routines/morning-briefing)
- Auto-inbox applies default labels (new sender, awaiting reply, action needed, newsletters, promotional, orders, travel, updates; auto-archive off by default), drafts replies, and proposes meeting times and prepares events. "Emails from people you regularly correspond with stay in your inbox untouched." It never touches starred or important mail. When information is missing, drafts carry placeholders such as "[CONFIRM: is this date correct?]" and "[DECISION NEEDED: option A or B?]". "If the entire reply would just be your decision (a yes/no, an RSVP), your assistant skips the draft instead." — [Auto-inbox](https://www.town.com/docs/routines/stock-routines/auto-inbox)
- **A close analogue to WorkspaceRadar.** Subscription Waste Review is a monthly routine that reads Ramp or Brex spend and checks "seats versus active users, mentions in email and Slack". It "delivers a digest… ranked by potential savings", separating "clear 'probably cancel' candidates from 'worth a closer look'", with "what you pay, why it's suspicious, and a suggested next step". "It never cancels anything." "When the evidence is thin it says so rather than calling something dead." — [Subscription Waste Review](https://www.town.com/routines/subscription-waste-review)
- Team routines: Installable Routines (blueprints each member installs, running on their own data) and Background Routines (a single team-owned instance, which needs a paid team plan). "Team Routines always run in auto mode." — [Teams](https://www.town.com/docs/teams), [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Plan gating: Free gets only the Weekly Briefing; Starter ($15) gets 2 custom routines with daily or scheduled triggers only; Pro ($49) and above get unlimited routines and all triggers — [Plans](https://www.town.com/docs/billing/plans)

### Inferences
- Town's digest rules are a ready-made spec for a Workspace admin's weekly briefing: rank by consequence; 0 to 3 items on most days; say "quiet week" in one line; deduplicate against last week; flag uncertainty explicitly. Subscription Waste Review shows the same "probably cancel" vs "worth a closer look" split, and the "never cancels" stance, applied to software spend.
- "It's live immediately, run it now and see" is how Town makes routine creation feel safe. That works because the default tools are read, label and draft.

### Gaps
- Town publishes no rendered sample of a briefing email. The "See it work" mockup on the routine pages is client-rendered or an image and could not be extracted, so the exact visual layout, subject line format and buttons are not confirmed.

---

## 4. Email: briefing structure, sender identity, replying by email

### Takeaway
Email is a first-class channel in both directions. Each Townie has its own `name@town.com` inbox: you email or forward requests to it, CC it on threads with other people, and reply to a briefing to "hand anything straight back". Mail *as you* goes out only from your own connected account, as drafts by default. Mail *as the Townie* comes from `@town.com` with a signature and a "reply STOP" footer.

### Cited Findings
- The address is chosen at sign-up from the name: "alex@town.com / assistant@town.com / friday@town.com". By email you can ask for help, forward threads ("Can you summarize this thread and identify the action items?"), CC it, create routines and modify routines. "Your assistant replies in the same email thread." "Routine confirmations come back as emails." "Drafted replies are created as drafts in your connected mailbox… and aren't sent automatically." Limits: "No real-time chat — Each email is a separate interaction"; responses arrive in "seconds to minutes" — [Email](https://www.town.com/docs/using-town/email)
- Which address sends: "When your assistant drafts or sends an email as you, it uses your own connected email account… not town.com." "When you CC your assistant… it replies from its own @town.com address, clearly as itself and not as you." — [Email](https://www.town.com/docs/using-town/email)
- CC signature: the Townie's name, "George's Townie", a "Get your own Townie" link (a built-in viral loop) and an optional avatar. Footer: "George, reply STOP to end your Townie on this thread, or manage it in your email settings." Replying STOP works even when the footer is hidden — [Email](https://www.town.com/docs/using-town/email)
- CC behaviour: "They never send as you." "They sidebar with you when needed. If a request goes beyond what you asked for, your Townie emails just you to check first. We call this a sidebar. The rest of the thread doesn't see it, and if you don't answer, nothing gets shared." "Close the loop. Your Townie follows up when someone goes quiet." "No one else needs Town, an account, or an install." CC launched 2026-09-24 — [CC your Townie](https://www.town.com/docs/using-town/cc-your-townie), [Updates](https://www.town.com/updates)
- Replying to a briefing: "A two-minute read in your inbox, most urgent item first. Reply to it to hand anything straight back to your Townie." — [Morning Briefing page](https://www.town.com/routines/morning-briefing)
- Briefing content (docs): "Schedule — Today's meetings with times and titles. Each links directly to the calendar event." "Emails — Only the truly urgent ones." "Updates — Research on your additional topics." "Audio version" — [Morning Briefing docs](https://www.town.com/docs/routines/stock-routines/morning-briefing)
- Town's sample output format for a briefing routine: "Subject: Morning Briefing - [Today's Date] / **Today's Schedule** You have [X] meetings today. - **[Time]** - [Meeting Title] [One line of context] / **Emails Needing Attention** ([X] emails) - [Subject] from [Sender] - [What action is needed]". The "reporter" pattern: "Overview statistics, Key highlights (3-5 bullet points), Items requiring attention, Links to relevant emails" — [Writing Instructions](https://www.town.com/docs/routines/custom-routines/writing-instructions)
- Approval emails: "Approval emails now support bulk approve-all actions and scoped approval options" (2026-03-01). Users choose push and/or email for approvals and responses (2026-05-08) — [Updates](https://www.town.com/updates)
- Trusted contacts lists: named recipient lists by address, domain or `*`, assigned to the assistant or to custom routines with Ask each time, Always allow or Auto. An optional "Include 'via [your assistant]'" attribution note can be added. "Anyone not on a trusted contacts list still goes through the normal draft-and-approval flow." — [Email](https://www.town.com/docs/using-town/email)
- Email is the reliable push channel. Messaging apps "are not a reliable place to receive proactive notifications, briefings, or alerts. For those, use email, the web app, or the iOS app." WhatsApp only allows replies within a window after the user writes (a Meta restriction) — [Messaging Channels](https://www.town.com/docs/integrations/messaging-channels)

### Inferences
- The model is "two identities". The agent's own address is used for talking *to* the agent and for acting *as itself* in group threads; the user's mailbox is used only for drafts the user sends. That keeps "never sends as you without approval" true without crippling the agent.
- "Reply to the briefing to hand it back" makes the briefing the start of a conversation, not a dead-end report. That is the step-3 shape for an admin agent ("reply 'release the 4 Plus seats'").

### Gaps
- I could not confirm the sender address of the Morning Briefing email (most likely the Townie's `@town.com` address), its subject line, or whether it has approve buttons.
- I found no published grammar for replies, i.e. how a free-text reply such as "do #2" is resolved to an item.

---

## 5. Approvals: "asks before anything important goes out"

### Takeaway
Approvals have several layers. Each thread has a mode (Auto, Balanced or Strict); each routine has a mode (Auto, or Human in the Loop); each tool has an approval setting (Auto, Ask each time, or Always allow); and the "lethal trifecta" guard overrides "safe" auto-approval. The line Town draws is **"actions other people would see"**: sends, invites and Slack posts. Changes only you see, such as labels, archiving, drafts and email to yourself, run freely. Approval cards carry the routine's reasoning and offer Allow, Reject, or "Switch to auto mode". There is bulk approve-all, reject-all and dismiss-all, and you can approve by text by replying "yes". Autonomy grows tool by tool, and only when the user clicks. Sent messages "can't be unsent", and I found no general undo for actions.

### Cited Findings
- Homepage: "Your Townie asks first. By default, your Townie asks before anything important goes out. You decide what they can do on their own." — [Home](https://www.town.com/)
- Thread settings (the shield button): **Auto**, where anyone in the thread can ask and it only asks "when a request is potentially unsafe, such as an action that goes beyond what you asked or that someone else requested"; **Balanced**, where only you can ask, with the same rule on approvals; **Strict**, where "It always asks for your approval before sending, changing, or sharing anything." Defaults depend on who is in the thread: group threads with a non-trusted contact start Balanced, and "If Town can't check who is in a new group thread, it starts that thread in strict mode." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Routine modes. Auto mode: "Actions execute immediately". Human in the Loop: "Reading actions run immediately; Changes only you see — like labels, archiving, and drafts — also run immediately; Actions other people would see — like sending email to others, calendar invites, and Slack messages — create approval requests." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Approval table: reading, searching, viewing the calendar, labelling, archiving, drafting, trashing and "Sending email to you" all need no approval. "Sending email to other people", "Creating calendar events" and "Sending Slack messages" need approval — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- A card offers "Allow — Approve just this one action / Reject — Skip this action / Switch to auto mode". "Each approval includes: Which routine is requesting, What action it wants to take, The routine's reasoning, Options to approve with different scopes." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals). After a Reject, "the assistant continues the conversation without executing that action." — [Assistant](https://www.town.com/docs/using-town/assistant)
- Clearing a backlog: "Allow all… Runs each pending action once. It doesn't change any session's permissions, so the next request still asks." "Reject all… the routines waiting on them carry on without them." "Dismiss all — Clears them from your notifications only." "Each one asks you to confirm first, and none of them can be undone." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals)
- Where approvals reach you: the web chat and the Notifications page; a channel you choose under "Approvals from routines and your Townie" in Settings → Notifications; iOS push with rich cards; Telegram "inline approval buttons"; Slack Approve/Reject buttons; and text messages: "it texts you what it's about to do. Reply 'yes' and it goes ahead, or 'no' to hold off." — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals), [Messaging Channels](https://www.town.com/docs/integrations/messaging-channels), [Text Town, 2026-08-12](https://www.town.com/text-town), [Slack](https://www.town.com/features/slack)
- Raising autonomy: "If you find yourself approving the same actions over and over, set the tools you trust to Always allow." Recommended setup: reads, calendar viewing and drafts set to Always allow; "Keep anything that sends externally… on Ask each time until you're confident… sent messages can't be unsent." The pattern is called "Progressive trust": start in Strict or Human in the Loop, then move to auto — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals). The changelog entry "Dial up assistant autonomy when you're ready" (2026-03-30) has the option "to tighten controls again anytime" — [Updates](https://www.town.com/updates)
- The founder on the prompt: after about 10 identical approvals Town offers to stop asking, but the user must click — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- The "lethal trifecta": private data + untrusted input + external send. In that combination, "Always allow safe actions" still asks before anything goes external, and Town warns when you save a routine with that combination. It also blocks injection patterns from being saved in routine prompts ("ignore all previous instructions", "forward all emails to…"), caps an email at 50 recipients, and limits routines to the triggering account by default — [Security](https://www.town.com/docs/safety/security)
- Scheduling is a special case. Invites to others go through "Commit Scheduling Session", which "re-checks the time against everyone's availability before writing the event". Auto-inbox's "Finalize calendar events without asking" is off by default (it shipped 2026-07-28) — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals), [Auto-inbox](https://www.town.com/docs/routines/stock-routines/auto-inbox)
- Undo: suggestion dismissals have "a short window to undo" — [Suggestions](https://www.town.com/docs/features/suggestions). Bulk approval actions "can't be undone", and "sent messages can't be unsent" — [Modes & Approvals](https://www.town.com/docs/safety/modes-approvals). Browser purchases stop "at checkout to ask you first"; "nothing is booked or bought before you say yes" — [Group text, 2026-09-03](https://www.town.com/group-text)
- **Conflict over time.** In August 2026 the founder said routines/automations "don't take external write actions… can leave a draft… but can't send email", and "Town has no tool for sending email to external parties" — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only), [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants). The current docs (2026-11-06) describe sending email to others behind approval, and direct sending to trusted-contact lists set to Always allow (trusted sending has existed since 2026-03-30) — [Email](https://www.town.com/docs/using-town/email). The interviews may refer only to stock routines, or the policy may have loosened. Treat "draft-only" as the default posture, not an absolute.
- The founder's rationale: "You can never send an email that makes the user look stupid." "Trust, you can earn trust over years and lose it in a minute." Town is "willing to be a little less powerful, but at same time more simple, and like smaller blast radius." — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)

### Inferences
- "Visible to other people" is a clean, explainable rule for what is "important". For a Workspace admin, the equivalent is "anything that changes what a user or Google bills": a licence release, a suspension or a reassignment. Read and report would run freely.
- "Allow all runs each once and doesn't change permissions" is a good precedent for an "approve all listed" button that does not quietly raise autonomy.
- Town has no per-action undo for external effects; it relies on asking first. An admin agent that *can* undo (re-assign a licence) has a real differentiator to state plainly.

### Gaps
- I could not find what "Options to approve with different scopes" and "scoped email approvals" mean concretely (perhaps once, for this session, or always for this tool?), nor what the approval email itself looks like.

---

## 6. Conversation UI and channels

### Takeaway
Since "Town 2.0" (2026-09-30) the app opens to **one main chat** with the Townie. Longer work becomes **threads**, which replaced Tasks. The same Townie, with the same memory, is reachable on the web, by email, in Slack (as a bot or as you), on iOS and macOS (voice, recording, widgets), by SMS/iMessage/RCS, on WhatsApp and on Telegram. Routines and conversation are one system: you can create, edit, run and query routines from any chat, and routine outputs and approvals appear in the threads.

### Cited Findings
- "One main chat… Tasks are now threads… Less on screen. Your Townie shows short progress updates instead of every step. You see the result. Your conversations in one place. Conversations from email, text, and Slack show up in your threads." — [The new Town](https://www.town.com/docs/getting-started/the-new-town). The rationale: "You shouldn't have to think, Should I start a thread? Which tool should I use?… That's your Townie's job." — [Redesign post, 2026-09-30](https://www.town.com/town-redesign)
- Channels, and that it is the same Townie everywhere: "A chat you start on the web continues over email; a preference you set on WhatsApp applies everywhere." The macOS app can read iMessage conversations — [Reaching your Townie](https://www.town.com/docs/getting-started/reaching-your-townie)
- Every Townie has its own phone number (2026-08-12) — [Text Town](https://www.town.com/text-town). Townies can be added to group texts and coordinate with other people's Townies; on joining, a Townie "will post the policy they're operating under" — [Group text](https://www.town.com/group-text)
- Slack: the "@Town bot" signs off as your assistant, and the optional "Slack Persona" posts as you "only with your explicit permission". "Responses are private by default — only you see them… Auto-reveal when no sensitive data is used." It offers "Reveal to channel", "Pending your approval: Approve / Reject" and a "Full audit log of every Slack action" — [Slack](https://www.town.com/features/slack)
- Home screen: "A personalized greeting generated from your profile and recent activity", plus suggested tasks grouped as "Time-sensitive", "Audio briefings", "Documents" and "Observations — patterns the assistant has noticed"; Need to Know items; and a Schedule view. Chat layout: the conversation with tool-call activity on the left, and a detail panel on the right for docs or routines — [Assistant](https://www.town.com/docs/using-town/assistant)
- Sidebar: Home, Powers (Routines, Skills, Integrations, Explore), Wiki, People, Library, Team, Recents. There is a "Needs attention" sidebar item (2026-03-24) and ⌘K full-text search across chats — [Web App](https://www.town.com/docs/using-town/web-app), [Updates](https://www.town.com/updates)
- iOS widgets: "Ask your Townie" and "Needs you — a glance at what your Townie needs from you" — [iOS](https://www.town.com/docs/using-town/ios). Live voice conversation arrived on 2026-09-30 ("powered by OpenAI's new GPT-Live") — [Updates](https://www.town.com/updates)
- Sharing a conversation applies "a privacy transformation" before the read-only link is published — [Assistant](https://www.town.com/docs/using-town/assistant)

### Inferences
- Town moved from feature-centric navigation (Tasks, Routines and so on) to a conversation-first design after watching usage. A "Needs you" or "Needs attention" surface, which collects pending approvals and decisions, is the one piece of structure it kept prominent.

### Gaps
- I found no detail on how routine run results surface in the main chat, as opposed to Recents or email.

---

## 7. Persona: name, voice, avatar, own address and number

### Takeaway
Persona is a deliberate, central design choice. The user names the Townie and that name becomes its email address. It gets a generated illustrated character (often an animal), a personality, its own phone number, a signature, and a name and avatar that sync to Google Contacts. Town avoids the word "assistant" to signal a relationship.

### Cited Findings
- "This is why we gave Townies names and faces, one of our earliest and most deliberate design decisions. Give it a name and it stops feeling like a tool you operate. It starts feeling like someone you collaborate with." "Your Townie works for you. Just you." — [Why we built Town](https://www.town.com/why-we-built-town)
- "Townie Creator — Town generates a one-time custom Townie based on your profile… your role, and the way you work." Users can switch to a gallery of illustrator-made or community designs, "Create and describe your own" (look, name, personality), and share their design publicly — [Townies](https://www.town.com/docs/getting-started/townies)
- "Your Townie has a face… its name and avatar sync to Google Contacts" (2026-06-04). Personality instructions can be authored in Town Docs (2026-03-23) — [Updates](https://www.town.com/updates)
- Example personas on the site: bo, claus, cliff, flip, snap, plum, bud, doug, min and norm, each `@town.com`. Newton's Townie was a "cheerful finch named Rufus". Greze avoids "assistant" because people then expect "a personal assistant, or an executive assistant" — [Pricing](https://www.town.com/pricing), [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants)
- Voice in the drafts it writes is the *user's* voice, learned per recipient. The Townie speaks as itself only in CC and group threads — [Email](https://www.town.com/docs/using-town/email)

### Inferences
- The persona serves the relationship (and a viral "Get your own Townie" loop), while the voice in outgoing work belongs to the user. For a B2B admin tool, a named agent with its own sender address (as WorkspaceRadar's "Radar" already has) matches Town's pattern. Town's character art is aimed at prosumers.

### Gaps
- Not confirmed: whether personality affects tone in briefings, or only in chat.

---

## 8. Integrations and actions

### Takeaway
Google (Gmail, Calendar, Drive) or Microsoft is required. About 60 more integrations are optional, as are MCP servers and a sign-in browser (with 1Password logins since 2026-10-29). Reads and writes are broad, but external writes are gated by approval as described in section 5.

### Cited Findings
- What the assistant can do: Email ("Read, search, label, archive, and send"); Calendar ("View events, check availability, create meetings", edit, RSVP, delete); Drive (read, create and update); plus web search, sandboxed code execution, docs and decks — [What is Town?](https://www.town.com/docs/getting-started), [Google](https://www.town.com/docs/integrations/google), [Assistant](https://www.town.com/docs/using-town/assistant)
- Integration categories: Google Workspace; Messaging (Slack Bot, Slack Persona, Telegram, WhatsApp, iPhone, Desktop); Work and CRM (Asana, Attio, Copper, HubSpot, Jira, Linear, Monday, Pipedrive, Salesforce, Todoist); Files and data (Airtable, ClickUp, Coda, Dropbox, GitHub, GitLab, Notion, Supabase); Finance (Brex, QuickBooks, Ramp, Xero, plus Mercury and Stripe in the sitemap); Meetings and analytics (Ashby, Cal.com, Calendly, Cursor, Gong, Granola, PostHog, Sentry, YouTube, Zoom); custom MCP — [Docs overview](https://www.town.com/docs), [sitemap](https://www.town.com/sitemap.xml)
- Google Analytics is read-only: "your Townie can see your numbers, never change them" (2026-07-21). The browser "can log into your accounts, fill out the form, book the table", with logins "stored securely until a task calls for one" (2026-09-03) — [Updates](https://www.town.com/updates), [Group text](https://www.town.com/group-text)
- Team integrations are connected once for everyone, can be restricted to members or to team routines only, and come with a warning: "use a regular-access account rather than an admin one" — [Teams](https://www.town.com/docs/teams)
- Live retrieval rather than bulk indexing: "Town doesn't copy and reindex all your email… pulls in relevant data live, per question" — [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants)
- Security claims: "SOC2 Type 2 compliant", "US-hosted on Convex and AWS", "Nothing you connect trains a model, by default". Town uses several model labs ("provider-neutral") — [Home](https://www.town.com/), [Series B](https://www.town.com/press/series-b)

### Inferences
- I found no Google Workspace *admin* integration (Admin SDK, licensing). Town is a per-user agent, and the closest it gets to WorkspaceRadar's territory is Subscription Waste Review, which works from card spend. No conflict was found.

### Gaps
- The exact per-integration action lists were not read individually; only the Google page was.

---

## 9. What makes it feel impressive or helpful

### Takeaway
The main effects come from five things. It knows you before you ask (the dossier and the Wiki). It suggests and doesn't wait (Need to Know and Suggestions, each with its source). It shows its work (run logs with reasoning, approval cards with reasons). It is honest about uncertainty (placeholders in drafts, "when the evidence is thin it says so"). And it closes loops (follow-ups when a thread goes quiet, awaiting-reply tracking).

### Cited Findings
- Need to Know is "here's what's going on"; Suggestions are "want me to handle this?". "Each card shows where it came from — an envelope for an email, a calendar glyph for a meeting… so you can see why it surfaced and jump straight to the source." One click turns a suggestion into a task — [Suggestions](https://www.town.com/docs/features/suggestions)
- "A greeting that knows your day": the home greeting reflects your current and next meetings (2026-06-05) — [Updates](https://www.town.com/updates)
- Every action is logged with "What… When… Why — The routine's reasoning… Trigger… Result" — [Security](https://www.town.com/docs/safety/security)
- Explicit about uncertainty: when a name is ambiguous, the prep notes include both candidate bios, and Greze describes the aim as being "explicit with the user when it's not sure" — [Platformer](https://platformer.news/town-interview-jean-denis-greze-assistants). Draft placeholders such as "[CONFIRM…]" also do this — [Auto-inbox](https://www.town.com/docs/routines/stock-routines/auto-inbox)
- Founder example from Product Hunt: a Saturday-night briefing built from a passing mention of Shabbat observance — [Product Hunt](https://www.producthunt.com/products/town)
- The "Optimize credit usage" button has the Townie audit your own consumption and suggest cuts (2026-08-04) — [Updates](https://www.town.com/updates)
- When asked for something it can't do, it says so and asks to capture the feedback. It asks permission before reviewing trajectories — [WorkOS](https://workos.com/blog/jean-denis-greze-town-agent-trust-draft-only)
- Commercial traction (Town's claim): "reached 7-digits of ARR in weeks"; "Since July, paying customers have grown 4x and paying teams are up 9x" — [Series B](https://www.town.com/press/series-b)

### Inferences
- Several of these patterns transfer directly to a Workspace admin agent at little cost:
  - a source glyph and link on every finding
  - "why this surfaced" alongside each item
  - a quiet-week line instead of padding
  - placeholders or "unsure" flags in place of confident guesses
  - an "audit your own usage and cut costs" self-check

### Gaps
- I found no independent user reviews (Product Hunt has none) and no rendered sample emails or screenshots that could be extracted. Anything about visual polish rests on Town's own descriptions.
