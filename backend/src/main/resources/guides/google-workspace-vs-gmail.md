---
path: /google-workspace-vs-gmail
lang: en-GB
type: TechArticle
title: Google Workspace vs Gmail: differences and cost per user
description: Free Gmail or Google Workspace? What really differs for a business: your own domain, who controls the account, storage, admin tools, and the cost per user.
updated: 2026-11-16
cta: Find Workspace licenses nobody uses, free
published: 2026-11-16
---

# Google Workspace vs Gmail: what is different, and when a business needs Workspace

**Gmail is the email service; Google Workspace is the paid subscription that runs Gmail for an
organisation.** A free Gmail account is a personal Google Account with an @gmail.com address and
15 GB of storage shared across Gmail, Drive and Photos. Google Workspace gives each person the same
Gmail, Drive, Meet, Calendar and Docs, but on **your own domain** (you@yourcompany.com), with more
storage, and with accounts that **your organisation controls** from an Admin console: an
administrator can access an account's data, suspend it, transfer its files or delete it. It costs from
{{PRICE:starter:annual}} per user per month (Business Starter, annual plan, excluding VAT). A
business needs Workspace when it wants email on its domain, more than one person, or the accounts to
stay with the business when someone leaves.

## The differences at a glance

| | Free Gmail | Google Workspace (Business editions) |
|---|---|---|
| Email address | you@gmail.com | you@yourcompany.com, on a domain you own |
| Who controls the account | The person who created it | Your organisation: an administrator can access its data, suspend or delete it, and decide which services it may use |
| Storage | 15 GB, shared across Gmail, Drive and Photos | 30 GB, 2 TB or 5 TB per user, pooled across the organisation |
| Users | One account per person, each on its own | Up to {{MAX_USERS}} on Business editions, managed together |
| Admin console | None | Users, licenses, security settings, reports and audit logs |
| Support | Help Center | 24/7 phone and email support, per Google's FAQ |
| Uptime commitment | None stated | 99.9% on business email, per Google's FAQ |
| Ads in Gmail | Yes | Google lists an "Ad-free email experience" for every Business edition |
| Retention and eDiscovery | No | Vault, on Business Plus |
| Price | Free | From {{PRICE:starter:annual}} per user per month, plus the domain |

The apps are the same apps; what Workspace adds is the domain, the storage, and an organisation that
owns and administers the accounts. Google's own summary is that Workspace adds "business-grade
services not included with Google's free consumer apps": custom business email, more storage, support
and administrative controls ([Google Workspace FAQ](https://workspace.google.com/intl/en_ie/faq/)).

## Who controls the account: the difference that matters when someone leaves

When a business runs on personal Gmail accounts, each mailbox belongs to the person who signed up for
it. Nobody else can reset its password, suspend it, or move its mail and files to a colleague. If that
person leaves, the customer conversations in it leave with them.

A Workspace account is a managed account. Google's help page for users of such accounts says the
administrator "can access and process your data", can delete the account or restrict access to its
data, and decides which Google services it may use
([Data access by your administrator](https://support.google.com/accounts/answer/181692?hl=en)). That
is what lets a business offboard someone properly: suspend the account the day they leave, transfer
their Drive files and calendars, then archive or delete it.
[Deleting a user](/google-workspace-delete-user) and [suspended users](/google-workspace-suspended-user)
show those steps and what each one costs.

## What Workspace costs compared with free Gmail

Free Gmail costs nothing. Workspace is billed per user, every month:

| | Business Starter | Business Standard | Business Plus |
|---|---|---|---|
| Per user per month, annual plan | {{PRICE:starter:annual}} | {{PRICE:standard:annual}} | {{PRICE:plus:annual}} |
| Per user per month, Flexible plan | {{PRICE:starter:flexible}} | {{PRICE:standard:flexible}} | {{PRICE:plus:flexible}} |
| Storage per user, pooled | 30 GB | 2 TB | 5 TB |
| 5 users, per month, annual plan | {{COST:starter:annual:5:month}} | {{COST:standard:annual:5:month}} | {{COST:plus:annual:5:month}} |

Google's standard list prices in euros, excluding VAT, as of {{AS_OF}}. The domain is billed
separately: "To use Google Workspace, you need a domain", and its cost "is separate from Google
Workspace" ([FAQ](https://workspace.google.com/intl/en_ie/faq/)). Shared addresses such as info@ or
sales@ don't need a license of their own: a Google Group or an alias receives that mail at no cost
([Gmail for business pricing](/gmail-for-business-pricing) explains both). Which of the three
editions a team needs is in [Starter vs Standard vs Plus](/google-workspace-starter-vs-standard-vs-plus).

## Can you use Gmail with your own domain for free?

Not as a mailbox on that domain. Three options come close, and each has a limit:

- **"Send as" from free Gmail.** A free account can send as another address you own, but the mailbox
  for that address stays with whoever hosts it. Google's Gmail Help says that from January 2027 Gmail
  will no longer support "Send as" for third-party addresses such as @yahoo.com or @outlook.com
  ([Send emails from a different address or alias](https://support.google.com/mail/answer/22370?hl=en)).
- **Business Starter on your @gmail.com address.** Google lets you "sign up for a Business edition
  with just your personal Gmail address", as a single-user account; a custom email address and up to
  300 users come only once you verify a domain
  ([Choose your Google Workspace edition](https://knowledge.workspace.google.com/admin/getting-started/editions/choose-your-google-workspace-edition)).
- **Google Workspace Individual.** For one-person businesses that keep their personal Gmail address
  and don't need to own a domain, signed up with the existing Google Account (same page). It adds
  premium features to that account, not an address on your domain.

## Moving from free Gmail to Google Workspace

A personal Gmail account can't be turned into a Workspace account. You create the Workspace account,
then copy the old mail and files into it:

1. Sign up for Workspace on your domain and create a user for each person.
2. Give each user a license and make sure Gmail and Google Drive are on for them.
3. As a super admin, open **Data > Data import & export > Data import** in the Admin console and
   click **Import** next to **Gmail and Google Drive**.
4. Enter the personal Gmail address as the **Source email address** and click **Request connection**.
   Its owner gets an email and must authorise the request within 24 hours.
5. Choose the Workspace user as the **Target account**, choose email messages, files or both, and
   click **Start import**.
6. Mail keeps arriving at the old address while you switch. Run a **delta import** at the end to
   copy what arrived since.

Google's [import guide](https://knowledge.workspace.google.com/admin/migrate/migrate-email-from-a-gmail-account?hl=en)
has the details, including what a delta import does and doesn't copy.

## When free Gmail is enough

A sole trader who is happy to write from an @gmail.com address, fits in 15 GB and doesn't need anyone
else to administer the account loses nothing by staying on free Gmail. The case for Workspace starts
with the second person, a domain on your business cards, or data the business must keep when people
change: Google counts each personalised address as a user, and each user as a license
([How licensing works](https://knowledge.workspace.google.com/admin/billing/how-licensing-works)).

## Already on Workspace: pay only for the mailboxes that are used

Once a business is on Workspace, the bill counts licenses, not people who use them. A leaver left
suspended, an info@ account on a full license, or a mailbox nobody has opened in months each costs as
much as an active colleague. [How to find unused Google Workspace licenses](/unused-google-workspace-licenses)
shows where the Admin console reports activity per user.

WorkspaceRadar's free scan does that check for the whole domain: it reads each account's Gmail activity, mail apps such as Outlook (IMAP/POP) included, and its Drive
and Chat activity from Google's reports over 90 days, and lists the idle licenses, suspended accounts
that still hold one, and shared mailboxes on a paid seat, each with its edition and list price.

{{CTA}}

## Questions

**Is Google Workspace the same as Gmail?**
No. Gmail is one of the apps in Google Workspace. Workspace is the paid subscription that gives an
organisation Gmail on its own domain, together with Drive, Meet, Calendar and the office apps, and an
Admin console to manage the accounts.

**Is Gmail free for business use?**
A free Gmail account costs nothing and can be used for work, but it has an @gmail.com address, 15 GB
of storage, and no one in the business can administer it. Email on your own domain needs a Workspace
license per user.

**Can I keep my @gmail.com address with Google Workspace?**
Yes, in two ways: Google Workspace Individual upgrades your existing Google Account, and Business
Starter can be started as a single-user account on a personal Gmail address. Individual never gives
you an address on your own domain; Business Starter does once you verify one.

**Can I move my Gmail emails to Google Workspace?**
Yes. A super admin imports them with Data import in the Admin console, after the owner of the Gmail
account authorises the request. Drive files can be imported in the same run.

**Does Google Workspace show ads in Gmail?**
Google lists an "Ad-free email experience" for every Business edition on its pricing page.

**What happens to a Workspace account when an employee leaves?**
The organisation keeps it. An administrator can suspend it, transfer its files and calendars, archive
it on a cheaper license, or delete it. A suspended account is still billed in full
([suspended users](/google-workspace-suspended-user)).

Sources: [Google Workspace FAQ](https://workspace.google.com/intl/en_ie/faq/),
[Google Workspace pricing (Ireland)](https://workspace.google.com/intl/en_ie/pricing.html),
Google One Help, [How your Google storage works](https://support.google.com/googleone/answer/9312312?hl=en),
Google Account Help, [Data access by your administrator or service provider](https://support.google.com/accounts/answer/181692?hl=en),
Gmail Help, [Send emails from a different address or alias](https://support.google.com/mail/answer/22370?hl=en),
and Google Workspace Admin Help,
[Choose your Google Workspace edition](https://knowledge.workspace.google.com/admin/getting-started/editions/choose-your-google-workspace-edition),
[Import Gmail and Drive data from a personal account](https://knowledge.workspace.google.com/admin/migrate/migrate-email-from-a-gmail-account?hl=en)
and [How licensing works](https://knowledge.workspace.google.com/admin/billing/how-licensing-works).
