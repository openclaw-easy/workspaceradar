---
path: /google-workspace-remove-license
lang: en-GB
type: TechArticle
title: How to remove a Google Workspace license from a user
description: Remove a Google Workspace license in the Admin console, keep the account if you need it, fix a missing Remove option, and see when the bill goes down.
updated: 2026-11-16
published: 2026-11-16
---

# How to remove a Google Workspace license from a user

To remove a Google Workspace license from one user, open **Directory > Users** in the Admin console,
open the user, click **Licenses**, switch the license off and click **Save**. For several users at
once, tick them in the list and choose **More > Remove Licenses**. If there is no switch to turn off,
**automatic licensing** is on for that subscription: Google doesn't let you remove one user's license
while it is, so turn it off under **Billing > License settings** first. Two things to know before you
click: Google warns that removing a license can lose the user's data, so archive an account whose mail
and files you need; and on an annual plan the bill only goes down at renewal.

## Remove a license from one user

1. In the Admin console, open **Directory > Users**. You need the User management privilege.
2. Click the user's name to open their account page, scroll down and click **Licenses**.
3. Click the service (your Workspace edition, or an add-on) to show its switch in the **Status**
   column.
4. Switch the license off and click **Save**.

The license is then free to give to someone else, but Google says it can take up to 24 hours before
you can assign it again.

## Remove licenses from several users

1. Open **Directory > Users** and tick the box next to each user.
2. At the top of the list, click **More**, then **Remove Licenses**.
3. Choose the service and click **Remove**.

A CSV upload can't do this: Google's bulk upload only **assigns** licenses (the
**New Licenses [UPLOAD ONLY]** column), it can't remove them. For hundreds of accounts, the
Enterprise License Manager API can remove a license from each user; Google lists it, Google Cloud
Directory Sync and the GAM command-line tool as the ways to manage licenses at scale.

## Why you can't remove the license

| What you see | Why | What to do |
|---|---|---|
| No on/off switch, or Remove Licenses is missing | Automatic licensing is on for that subscription or organisational unit | Turn it off under **Billing > License settings**, for the whole organisation or by overriding it for one organisational unit. Licenses already assigned stay assigned |
| The **License settings** page says you have no access | On a domain with one subscription, the page can stay closed even to a super admin | Adding the free Cloud Identity edition opened it on our own domain ([license management](/google-workspace-license-management) has the details) |
| The license comes back | Google Cloud Directory Sync, or a script, assigns it again | Change the sync rule, or remove the user from the group or query that licenses them |
| You can't assign the freed license yet | Google can take up to 24 hours to free it | Wait, then assign it |
| The controls aren't there at all | Your admin role lacks a privilege | License settings needs License management; the Users page needs User management |

## What happens to the account and its data

Removing a license doesn't delete the account. The user stays in your directory and can still be
found, renamed, archived or deleted later. What changes is what the account can use: Google states
that a user must have a Google Workspace license before they can use Gmail, Drive or any other
Workspace tool. If your organisation also has the free Cloud Identity edition, Google's Cloud Identity
documentation says a user whose Workspace license you remove keeps their free Cloud Identity license,
so the account can still sign in to the services that need only an identity.

The data is the risk. Google's own words are "If you remove a user's license, you might lose their
data", and it points to archiving instead. Decide what the account is for before you remove anything:

| You want to | Do this | What it costs afterwards |
|---|---|---|
| Keep a leaver's mail and files, stop paying a full license | Archive the account ([Archived User license](/google-workspace-archived-user-license)) | The Archived User license |
| Keep an account that only needs to sign in | Remove the Workspace license; with Cloud Identity Free it keeps a free identity license | Nothing for that user |
| Remove someone who has left, keeping nothing in their account | Transfer their files and mail, then delete the user ([delete a user](/google-workspace-delete-user)) | Nothing |
| Block access for a few days while you decide | Suspend the user ([suspended users](/google-workspace-suspended-user)) | The full license, as before |
| Give the license to a new hire | Remove it, wait up to 24 hours, assign it | No new license to buy |

## Does removing a license lower the bill?

It depends on your payment plan, not on the click:

- **Flexible plan.** You pay each month for the users you have. Deleting a user, or moving them to an
  Archived User license, lowers the next payment. A Business Standard user you stop paying for is
  {{PRICE:standard:flexible}} a month on the Flexible plan.
- **Annual plan.** You committed to a number of licenses for the year, and Google states you can
  reduce licenses only when it's time to renew. A license you remove mid-term is free for a new hire,
  so you don't buy another, but the payment stays the same. To pay for fewer from the next term, set
  the subscription to **Auto-renew my contract with fewer licenses** under **Billing > Subscriptions**
  and reduce the accounts before the renewal date. Each Business Standard license you drop then saves
  {{COST:standard:annual:1:year}} a year at the annual rate.
- **Add-ons.** Removing an add-on license partway through a month can still cost the full month, and
  removing it from one user and giving it to another in the same month can mean paying for two.

[Google Workspace license management](/google-workspace-license-management) covers the renewal step
by step, [Flexible vs annual plan](/google-workspace-flexible-vs-annual-plan) shows which plan suits
a changing team, and the [pricing guide](/google-workspace-pricing) has every edition's price.

## Before you remove a license

1. **Check that it is really unused.** Look at the account's Gmail, Drive and Chat activity over the
   last 90 days, not only its last sign-in.
   [How to find unused Google Workspace licenses](/unused-google-workspace-licenses) shows where.
2. **Decide about the data.** Archive, transfer or export first; removing the license is not the way
   to keep anything.
3. **Check for an admin role.** An account that administers the domain needs a decision of its own,
   especially if it is the only super admin
   ([security checklist](/google-workspace-security-checklist)).
4. **Check add-ons.** Remove add-on licenses at the end of a month where you can.
5. **Check automatic licensing.** If it's on, turn it off first, or the license can't be removed and
   new accounts keep taking one.

## Doing this for every idle account

The Admin console removes licenses one screen at a time and doesn't tell you which ones nobody uses.
WorkspaceRadar's free scan lists every license held by an account with no Gmail, Drive or Chat
activity, mail apps such as Outlook (IMAP/POP) included, with its edition and what it costs. On the paid plan you can approve a release, one at a
time or as a listed set: the app re-reads the seat from Google first, removes only that license, keeps
Google's request and response, and can put the license back for 14 days. Like the Admin console, it
can't remove a license while automatic licensing is on, and says so.

{{CTA}}

## Questions

**Why is there no option to remove a license in the Admin console?**
Automatic licensing is on for that subscription or organisational unit. While it is, Google doesn't
let you remove an individual user's license. Turn it off under Billing > License settings; the
licenses users already hold stay assigned.

**Can I remove a license and keep the user?**
Yes. The account stays in your directory. Without a Workspace license it can't use Gmail, Drive and
the other Workspace tools; with Cloud Identity Free it keeps a free identity license.

**Does removing a license delete the user's email?**
It can: Google warns that removing a user's license might lose their data. Archive the account to keep
its mail and files on a cheaper license, or migrate the mail before you remove anything.

**Can I remove licenses with a CSV upload?**
No. The bulk upload assigns licenses only. Use More > Remove Licenses on the Users page, or the
Enterprise License Manager API.

**How soon can I give the license to someone else?**
Google says you may have to wait up to 24 hours after removing it before you can assign it again.

**Will removing licenses lower my annual-plan bill?**
Not before renewal. On an annual plan you pay for the committed number for the whole term; set the
subscription to renew with fewer licenses and reduce the accounts before the renewal date.

Sources: Google Workspace Admin Help,
[Assign, remove, and reassign licenses](https://knowledge.workspace.google.com/admin/billing/assign-remove-and-reassign-licenses),
[Set automatic licensing for organizational units](https://knowledge.workspace.google.com/admin/billing/set-automatic-licensing-for-organizational-units),
[How licensing works](https://knowledge.workspace.google.com/admin/billing/how-licensing-works),
[Ways to manage and assign licenses](https://knowledge.workspace.google.com/admin/getting-started/editions/ways-to-manage-and-assign-licenses)
and [Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses);
Google Cloud documentation,
[How licensing works for Cloud Identity](https://docs.cloud.google.com/identity/docs/how-to/how-licensing-works-for-cloud-identity).
