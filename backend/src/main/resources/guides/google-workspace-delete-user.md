---
path: /google-workspace-delete-user
lang: en-GB
type: TechArticle
title: Delete a user in Google Workspace: data, license, steps
description: What happens when you delete a Google Workspace user: which data goes, what to transfer first, the 20-day restore window, and when the license stops costing.
updated: 2026-11-16
published: 2026-11-16
---

# Delete a user in Google Workspace: what happens to their data and license

Deleting a user in Google Workspace removes the account and the data it owns: its Gmail, the Drive
files it owns, its calendars and its Sites, unless you transfer them first. Google keeps some of that
data for **20 days**, and within those 20 days you can restore the user. A super admin can transfer the
user's Drive files, primary calendar and Data Studio assets as part of the deletion; email is not
transferred automatically, so migrate it or redirect new mail before you delete. On the Flexible plan
the bill drops from the deletion; on an annual plan the license stays on the bill until renewal, and
you can give it to someone else in the meantime.

## What deleting removes, and what stays

| | After you delete the user |
|---|---|
| Gmail messages and attachments | Deleted, unless migrated to another account first |
| Drive files the user owns | Kept 20 days, reachable only by restoring the user; then deleted, unless transferred |
| Files in shared drives | Stay: the organisation owns them |
| Files other people own and shared with the user | Stay with their owners |
| Primary calendar and shared calendars the user owns | Kept 20 days, then deleted, unless transferred |
| Sites pages the user created | Deleted, unless transferred with the Drive files |
| Groups the user created | Stay, even if the user was the only member |
| The email address | Freed 20 days after deletion; before then you can give it to another user |
| Vault retention rules and holds | No longer apply; the data can be purged at once, even if you restore the user |

## Before you delete: transfer what you need

Google's checklist for a leaver, in the order it matters:

1. **Email.** Migrate the mailbox to another account, or redirect the address's incoming mail to
   someone else. Deleting doesn't move email anywhere.
2. **Drive and Docs files.** Transfer ownership to a colleague. A super admin can do it in the delete
   dialog; any other admin has to transfer them before deleting the user.
3. **Calendars.** The primary calendar moves with a super admin's transfer; group calendars the user
   owns must be transferred before deletion to be kept.
4. **Everything else the user alone owns:** Data Studio assets, Classroom classes, Google Play
   developer apps, and Brand Account assets such as a YouTube channel. Ask the user to name a new
   owner for anything only they own.
5. **Admin roles.** Remove the user's admin role first. You can't delete your own admin account:
   another super admin has to.
6. **Litigation holds.** A user on a Vault hold can't be deleted until a Vault admin lifts it, which
   can take up to 48 hours.

For many leavers at once, Google points to its Data Export tool rather than one transfer at a time.

## How to delete a user in the Admin console

1. Open **Directory > Users**. You need the User management privilege.
2. Point at the user, click **More options**, then **Delete user**. For several users, tick them and
   choose **More options > Delete selected users**.
3. As a super admin, next to **Data in other apps**, choose **Transfer** and enter the recipient,
   or **Don't transfer data**. Other admins confirm instead that they understand the impact.
4. Click **Delete User**.

If you transfer data, the account stays suspended until the transfer finishes, then it is deleted and
the recipient gets an email. If the transfer fails, nothing is deleted.

## What happens to the license and the bill

- **Flexible plan.** Google prorates the bill: a deleted Business Standard user stops costing
  {{PRICE:standard:flexible}} a month. An **add-on** license on that user can still cost the full
  month.
- **Annual plan.** Deleting a user doesn't reduce the number of licenses you pay for or change the
  bill. The freed license can go to another user, and restoring the deleted user later then needs
  another license. To pay for fewer licenses, renew with fewer: the steps are in
  [Google Workspace license management](/google-workspace-license-management).

On either plan, a deleted user costs nothing more for their own account, which is the difference
from suspending: a suspended user is billed as a full license
([suspended users](/google-workspace-suspended-user)).

## Delete, archive or suspend?

Google's own advice is not to delete a user to save license costs when you need their data, and not to
delete to block access for a while:

| Situation | Better choice | Why |
|---|---|---|
| The person left and you need nothing from the account | Transfer files, redirect mail, **delete** | No further cost |
| You must keep their mail and files, for retention or an audit | **Archive** | Keeps the data on a cheaper Archived User license ([costs and steps](/google-workspace-archived-user-license)) |
| You need to block access now and decide later | **Suspend**, briefly | Data kept, sign-in blocked, but billed in full |
| They only need to sign in, not use Gmail or Drive | **Remove the Workspace license** | The account stays ([how](/google-workspace-remove-license)) |

## After deleting: close the doors

Google lists three security steps for a deleted user's devices and sessions: **wipe** the user's mobile
devices, **reset** their sign-in cookies, and **revoke** their security keys. Remember too what lives
outside Workspace: third-party apps the user authorised with their Workspace account, and any mail
forwarding they set up to an outside address before leaving. The
[security checklist](/google-workspace-security-checklist) shows where to find both.

## An offboarding routine

1. Decide: delete, archive or keep suspended for a few days.
2. Transfer Drive files and calendars; migrate or redirect the mail.
3. Remove admin roles; check the account isn't the only super admin.
4. Delete (or archive) the user.
5. Wipe devices, reset sign-in cookies, revoke security keys.
6. On an annual plan, note the freed license for the next hire or the next renewal.

Leavers who were only ever suspended, or never offboarded at all, are the most common unused licenses.
[How to find unused Google Workspace licenses](/unused-google-workspace-licenses) shows how to find
them by activity.

{{CTA}}

## Questions

**Can I restore a deleted Google Workspace user?**
Yes, within 20 days of deleting them. Restoring brings back their Gmail, the Drive files that weren't
transferred, and their primary and shared calendars. After 20 days the data is gone.

**Does deleting a user lower my Google Workspace bill?**
On the Flexible plan, yes, prorated from the deletion. On an annual plan, no: the license stays on the
bill until renewal, but you can assign it to someone else.

**Is the user's email deleted?**
Yes, unless you migrate it to another account first. To keep receiving mail sent to the address,
redirect it before deleting, or give the address to another user within the 20 days.

**What happens to files in shared drives?**
Nothing: the organisation owns them, so they stay where they are.

**Can I delete my own admin account?**
No. Give another user super admin rights, and that user deletes your account.

**Should I delete or archive a former employee?**
Archive if you must keep their mail and files; delete if you don't, after transferring what the team
needs. A suspended account costs a full license, so it is the wrong long-term state.

Sources: Google Workspace Admin Help,
[Delete or remove a user from your organization](https://knowledge.workspace.google.com/admin/users/delete-or-remove-a-user-from-your-organization),
[Suspend a user temporarily](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily),
[Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
and [Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses).
