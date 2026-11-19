---
path: /google-workspace-suspended-user
lang: en-GB
type: TechArticle
title: Google Workspace suspended user: billing and what happens
description: A suspended Google Workspace user is billed like an active one. What suspending blocks and keeps, why Google suspends accounts, and when to archive instead.
updated: 2026-11-16
cta: Find suspended users still billed in full, free
published: 2026-11-16
---

# Suspended users in Google Workspace: what they cost and what happens

**Yes, a suspended user is still billed.** Google charges suspended accounts at the same rate as
active ones, on the annual plan and on the Flexible plan alike, so a suspended Business Standard user
costs {{PRICE:standard:annual}} a month on an annual plan, exactly as before. Suspending blocks the
user's access to Gmail, Drive and the other Workspace services and blocks new email and calendar
invitations, but deletes nothing: you can reactivate the account at any time. That makes suspension
right for a few days while you decide, and expensive for a former employee left suspended for months.
To keep the data for less, archive the account; to stop paying altogether, transfer what you need and
delete it.

## What suspending does

| | While the user is suspended |
|---|---|
| Gmail, Drive, Calendar and other Workspace services | Unavailable to the user |
| Email, documents, calendars and other data | Kept, nothing is deleted |
| New email and calendar invitations | Blocked (if Google, not an admin, suspended the account, mail may still arrive) |
| Documents the user shared | Collaborators keep their access |
| Events the user created | Stay on invitees' calendars |
| Shared Keep notes | Unavailable to collaborators too |
| Brand Account assets only the user owns | Unavailable to the user |
| The license | Still assigned and still billed |
| Restoring | Possible at any time, except after a serious Terms of Service violation |

## What a suspended user costs

A suspended account costs the same as the license it holds, every month it stays suspended:

| Edition | Per month, annual plan | Per year, annual plan | Per month, Flexible plan |
|---|---|---|---|
| Business Starter | {{PRICE:starter:annual}} | {{COST:starter:annual:1:year}} | {{PRICE:starter:flexible}} |
| Business Standard | {{PRICE:standard:annual}} | {{COST:standard:annual:1:year}} | {{PRICE:standard:flexible}} |
| Business Plus | {{PRICE:plus:annual}} | {{COST:plus:annual:1:year}} | {{PRICE:plus:flexible}} |

Google's standard list prices in euros, excluding VAT, as of {{AS_OF}}. Five leavers left suspended on
Business Standard cost {{COST:standard:annual:5:year}} a year on the annual plan. Add-on licenses the
user holds stay assigned to the suspended account until you remove them.

## How to suspend a user

1. In the Admin console, open **Directory > Users**. You need the User management privilege.
2. Point at the user, click **More options**, then **Suspend user**. Or open the user's account page
   and click **Suspend user** on the left.
3. Click **Suspend** to confirm.

For many users, update them with the users CSV, setting **New Status [Upload Only]** to
**Suspended**, or set the `suspended` flag through the Admin SDK Directory API.

## How to reactivate a suspended user

1. Open **Directory > Users**, click **Add a filter**, choose **User status**, tick **Suspended** and
   click **Apply**.
2. On the user's row, click **More options > Reactivate**, then **Reactivate** to confirm.

In bulk, enter **Active** in the **New Status [Upload Only]** column of the users CSV. If there is no
Reactivate option, Google suspended the account itself; the reason is shown at the top of the user's
account page.

## When Google suspends an account itself

Not every suspended account was suspended by an admin. Google lists these reasons for suspending a
user on its own:

- the account exceeded Gmail's account limits, or sent what looked like spam;
- Google detected suspicious sign-in activity on the account;
- an unverified sign-in, or many accounts added in a short time;
- a date of birth below the minimum age;
- a breach of Google's Terms of Service, which can't be restored by you or by Google support.

An account Google suspended for suspicious sign-ins is a security problem before it is a billing one:
check the account's recent sign-ins and its 2-step verification
([security checklist](/google-workspace-security-checklist)).

## Suspend, archive or delete

| | Suspended | Archived | Deleted |
|---|---|---|---|
| License billed | The full license | The Archived User license | Nothing |
| Data | Kept | Kept | Gone after 20 days, unless transferred |
| Sign-in | Blocked | Blocked | Account no longer exists |
| Best for | A few days, while you decide | A leaver whose mail and files you must keep | A leaver you need nothing from |

Google's own advice is the same: to avoid paying for an account you no longer need, delete it
instead of leaving it suspended. [What an Archived User license costs](/google-workspace-archived-user-license)
explains archiving, and [deleting a user](/google-workspace-delete-user) what to transfer first.

## Find the suspended users that still cost money

In **Directory > Users**, filter on **User status: Suspended**. Each one holds a license unless you
archived it or removed its license, and Google bills it. The **Accounts** report under **Reporting >
User reports** shows each account's status in a column you can export. On an annual plan, settle
them before renewal: a suspended account you delete or archive mid-term frees a license for a new
hire, and the bill shrinks when you renew with fewer.

WorkspaceRadar's free scan lists suspended accounts that still hold a license, with what each costs,
next to the active accounts with no Gmail, Drive or Chat activity, mail apps such as Outlook (IMAP/POP) included.

{{CTA}}

## Questions

**Is a suspended user charged in Google Workspace?**
Yes. Google charges suspended accounts at the same rate as active ones, on the annual and the
Flexible plan.

**Does a suspended user still receive email?**
No, new email and calendar invitations are blocked. If Google rather than an admin suspended the
account, mail may still be delivered. To keep an address receiving mail, give it to a Google Group or
an alias on another user's account.

**How long can a user stay suspended?**
Google sets no limit, and you can reactivate the account at any time. Every month it stays
suspended, it costs a full license.

**Does suspending a user free up their license?**
No. The license stays with the suspended account. Archive or delete the account to free it.

**Can I remove the license from a suspended user?**
You can remove a license from any user, but Google warns that removing a license can lose the user's
data. Archiving keeps the data on a cheaper license ([removing a license](/google-workspace-remove-license)).

**Why can't I reactivate a suspended user?**
Google suspended the account itself. The reason is at the top of the user's account page; accounts
suspended for a serious Terms of Service violation can't be restored.

Sources: Google Workspace Admin Help,
[Suspend a user temporarily](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily),
[Restore a suspended user](https://knowledge.workspace.google.com/admin/users/restore-a-suspended-user),
[User reports: Accounts](https://knowledge.workspace.google.com/admin/reports/user-reports-accounts),
[Assign, remove, and reassign licenses](https://knowledge.workspace.google.com/admin/billing/assign-remove-and-reassign-licenses)
and [Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts).
