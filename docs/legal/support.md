<!--
Support page, final since 2026-10-05. The Marketplace requires a Support URL. Rule 5 (self-serve, no sales call)
means support is written, never a booked call. Defaults chosen: see docs/legal/README.md.
Every answer below describes what the code does on master; re-check it when that changes.
-->

# Support

**Contact:** the [contact form](/contact) or {{SUPPORT_EMAIL}}. We reply by email within
two working days. There are no calls to book.

Please tell us your primary domain. **Do not send us employee lists or screenshots containing
personal data** unless we ask for something specific.

---

## Common questions

**Why doesn't the app just use "last sign-in" like the Admin console?**
Signing in isn't the same as using a licence. A person can sign in once a month and do nothing
else. The app reads Google's usage reports (Gmail, Drive and Chat activity) and compares them
with the licence each person holds and what it costs. The Admin console shows neither of those
side by side, and it can't sort or filter stale accounts that way.

**Why does Google say the app can "manage" licences?**
Google offers only one licensing permission, and it's described as read and write. The app changes
nothing without your approval: a licence is released, or put back, only when
you approve that specific proposal in the app, and every change is logged with Google's response.
An approval still waiting to run can be withdrawn. You can also schedule an approved release for a later date, such as the week before your renewal. You remain responsible for each approval and for its effect on your Google contract.

**Approving a release failed: "automatic licensing looks to be on".**
Google won't let any app remove one person's licence while automatic licensing is on. Nothing changed.
Turn it off in the Admin console under Billing, Licence settings. On a domain with one subscription that
page can say you have no access until you add the free Cloud Identity edition (Billing, Buy or upgrade),
which means accepting Google Cloud's agreement, so read it first. New users then no longer get a licence
by themselves. If the seat still qualifies, the app proposes the release again after the next scan.

**The price is wrong.**
Google doesn't tell apps what you pay, so the app uses Google's published list price and labels
it as an estimate. Enter your real price in Settings, and every figure is recalculated with it
and marked as declared by you. Some licences (for example Enterprise, Frontline and AI add-ons)
have no published price, and they show "no price" until you enter one.

**My invoice isn't in euros.**
Set your billing currency in Settings (euros, US dollars or pounds). Every figure is recalculated
in it. The app never converts between currencies, so a licence with no published price in your
currency shows "no price" until you enter your rate. Prices you entered in the old currency are
removed when you switch.

**"Monthly licence spend" shows a dash.**
No licence in your domain could be priced yet, and the app won't show 0.00 for a cost it doesn't
know. Enter your prices in Settings. When only some licences are priced, the total says how many
seats it leaves out.

**It says I could save money "now", but I'm on an annual plan.**
Tell the app your plan type and renewal date in Settings. On an annual or commitment plan,
Google usually won't let you reduce licences before renewal, so the app then shows the saving as
realisable at renewal.

**An account marked inactive belongs to someone who is working.**
Google's usage reports arrive several days late, and they only cover Gmail, Drive, Chat and
sign-ins. Someone who works mainly in Calendar, Meet or a third-party app can look inactive.
Open the account's row to see exactly which activity was checked and when.

**Some people show "unknown".**
The app couldn't get a usage report for them, so it doesn't guess. A later scan may fill them
in, for example once Google's reports have caught up.

**Where do I enter how many licences we pay for?**
In Settings, in the licence table under "Price overrides": "Seats you pay for", from your Google invoice. Seats paid for
but assigned to no one then show on the dashboard. On a Flexible plan Google bills per user, so
there is nothing to enter and nothing to recover.

**Why does it suggest a cheaper edition?**
Your whole domain's storage would fit the cheaper Business edition with room to spare (and, when
leaving Business Plus, nobody used Vault). Before you switch, check what we can't measure: whether
anyone records Meet calls or holds meetings bigger than the cheaper edition allows. You change the
edition yourself, in the Google Admin console under Billing.

**Why is info@ (or office@) listed as a shared mailbox?**
It is named for a role, receives mail, and in our sampled dates nobody created a file or sent a
Chat message from it: the shape of an inbox several people read. A free Google Group with a shared
inbox, or an alias on someone's account, does the same. It's a suggestion: check who reads it first.

**The forwarding check says it couldn't check.**
It reads Google's sign-in audit log, which needs the audit permission. If it was declined when you
connected, reconnect and allow it. We keep only the domain mail is forwarded to, never the address.

**How do I stop the weekly scan?**
Turn it off on the History screen. After that, the app contacts Google for your domain only when
you sign in or open the app (which starts a scan if none is recent and your plan allows one), when you
start a scan, when a change you approved runs, and when the domain is disconnected. The daily check of
Google's admin and sign-in logs between scans stops with it.

**How do I delete everything?**
Go to **Settings → Disconnect this domain**. The app withdraws its access at Google and deletes
all of your domain's data at once. If Google doesn't confirm the withdrawal, remove the app in
Admin console → Security → Access and data control → API controls → Manage
third-party app access.

**Privacy and data processing:** [Privacy Policy](/privacy) ·
[Data Processing Agreement](/dpa) · [Terms of Service](/terms) · [Impressum](/impressum)
