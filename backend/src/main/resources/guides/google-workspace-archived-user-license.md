---
path: /google-workspace-archived-user-license
lang: en-GB
type: TechArticle
title: Google Workspace Archived User license cost ({{AS_OF_YEAR}})
description: Archived users still cost money: an Archived User license every month. Suspended users cost a full license. Where to see your price, and when to delete.
cta: Find suspended users still billed in full, free
updated: 2026-11-16
published: 2026-11-03
alternate-en: /google-workspace-archived-user-license
alternate-de: /de/google-workspace-archivierte-nutzer-lizenz
alternate-x-default: /google-workspace-archived-user-license
---

# Google Workspace Archived User license: what it costs and how it works

**Yes, an archived user still costs money:** Google bills an Archived User license for it every
month until you delete the account, and a suspended user costs more, a full license. An
**Archived User license** keeps a former employee's Gmail, Drive and other Workspace data without
a full license: the account can't sign in, it leaves the address list, and its full license can go to
someone else within 24 hours. **Google publishes no price for it.** On the Flexible plan an Archived
User license is added to your next monthly payment when you archive someone; on an annual plan you
buy a "Google Workspace [edition] – Archived User" subscription under **Billing > Subscriptions**,
and that is where its price appears. A full Business license costs {{PRICE:starter:annual}} to
{{PRICE:plus:annual}} per user per month on an annual plan, so what you save by archiving is that
figure minus what your Archived User subscription charges, every month you keep the account.

## What an Archived User license costs

- **Google states no list price.** Its pricing page and its Admin Help pages on
  [archiving former employees](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
  and [adding Archived User licenses](https://knowledge.workspace.google.com/admin/billing/add-archived-user-licenses)
  give no figure (checked 3 November 2026). Third-party blogs quote a few dollars a month per
  archived user; those are not Google's published prices, and this page repeats none of them.
- **Where you see your price.** On the **Flexible plan** you don't buy Archived User licenses
  separately: Google adds one when you archive a user and charges it on the next monthly payment.
  On an **annual plan** the subscription is listed in Billing > Subscriptions, and buying more
  raises the monthly payment; you can buy more only once all current ones are assigned. Bought
  through a reseller, the reseller quotes it.
- **It matches your edition.** A Business Plus customer buys "Business Plus – Archived User"
  licenses. If you move your main subscription to another edition, the Archived User subscription
  has to move with it before you can archive more users.
- **The saving is a monthly difference, for years.** An account archived for five years is sixty
  payments. Compare the archived price with the full price above, and with the cost of exporting
  the data and deleting the account, which is zero.

## Which editions can archive users

Google lists Business Starter, Business Standard and Business Plus; Enterprise Standard and
Enterprise Plus; and Education Fundamentals, Education Standard and Education Plus. Education
editions include Archived User licenses in the subscription; the Business and Enterprise editions
pay for them.

## What an archived account keeps, and what it loses

| | Archived user |
|---|---|
| Gmail, Drive, Calendar and other Workspace data | Kept, in the data region you set |
| Vault | Retention rules and holds apply if you have Vault; licensed admins can search and export |
| Storage | Counts toward the organisation's pooled storage |
| Add-ons (Vault, Google Voice) | Stay with the user until you remove them |
| Sign-in | Not possible, on any system |
| New email and calendar invitations | Blocked |
| Address list | Removed from the Global Address List; shown as archived in the directory |
| Status changes | Can be deleted or unarchived, not suspended |

If the address must keep receiving mail, give it to a Google Group or an alias on a current
employee's account before you archive: both are free.

## How to archive a user in the Admin console

1. Open **Directory > Users** and point at the user.
2. Click **More options**. On the Business editions choose **Delete user**, then **Archive user**;
   on the Enterprise editions choose **Archive user** directly.
3. Click **Done**.

In bulk, upload the users CSV with **Archived** in the **New Status [Upload Only]** column, or set
the account's `archived` flag through the Admin SDK Directory API. On an annual plan you need an
unassigned Archived User license first, and newly bought licenses can take up to 48 hours to appear.
The user's full license becomes available to reassign within 24 hours.

**Unarchiving** needs a free full license of the user's edition; without one the step fails and the
user stays archived. After unarchiving, assign the Workspace license by hand.

## Suspend, archive or delete: what each costs

| | Suspended | Archived | Deleted |
|---|---|---|---|
| License billed | The full license | The Archived User license | Nothing |
| Data | Kept | Kept; Vault applies | Gone after Google's short restore window |
| Sign-in | Blocked | Blocked | Account no longer exists |
| Reversible | Yes | Yes, with a free license | Only briefly |

Suspending is the expensive option: Google bills a suspended user like an active one, so a leaver
who is "only suspended" costs the full {{PRICE:standard:annual}} a month on Business Standard. It is
the right state for a few days while you decide, not for a year.

{{CTA}}

## When archiving is worth it, and when deleting is cheaper

- **You must keep the mailbox** for your own retention rules, an audit or a legal hold: archive, and
  put Vault retention on it if you have Vault.
- **You will need to search the mail occasionally:** archive. An exported mailbox is harder to
  search than an archived one in Vault.
- **You only need the files:** transfer Drive ownership to a colleague (the Admin console offers it
  when you delete a user), forward the address through a Group or alias, then delete.
- **You need nothing:** export what the law or the team needs, then delete. No monthly payment.
- **Not sure yet:** archive now. On an annual plan, settle the list before renewal, when the
  Archived User count can also be reduced.

Archived accounts are easy to forget. Count them in the same review as your unused licenses:
[How to find unused Google Workspace licenses](/unused-google-workspace-licenses) covers the
routine, and [Google Workspace license management](/google-workspace-license-management) where each
step sits in the Admin console.

{{CTA}}

## Questions

**Does an archived user still cost money?**
Yes: the Archived User license, every month, until you delete the account. It costs less than a
full license, but it is not free on the Business and Enterprise editions.

**Is suspending cheaper than archiving?**
No. A suspended user is billed as a full license. Archiving is the cheaper way to keep the data.

**Can an archived user still receive email?**
No, new mail and calendar invitations are blocked. Set up a Group or an alias for the address
before archiving if mail must still arrive.

**Does an archived user's data count against our storage?**
Yes. It counts toward the organisation's pooled storage.

**How soon can I give the freed license to a new hire?**
Within 24 hours of archiving.

**Do I have to buy Archived User licenses before I can archive anyone?**
On the Flexible plan, no: one is added when you archive and billed from the next payment. On an
annual plan you need an Archived User subscription with a free license, bought under Billing >
Subscriptions.

Sources: Google Workspace Admin Help,
[Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
and [Add Archived User licenses](https://knowledge.workspace.google.com/admin/billing/add-archived-user-licenses).
