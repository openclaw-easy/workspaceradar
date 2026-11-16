---
path: /google-workspace-starter-vs-standard-vs-plus
lang: en-GB
type: TechArticle
title: Google Workspace Starter vs Standard vs Plus: which to pick
description: Business Starter, Standard or Plus? What each Google Workspace edition adds, the price per user in euros, the storage check to do first, and how to downgrade.
updated: 2026-11-16
cta: Check whether a smaller edition fits, free
published: 2026-11-16
---

# Google Workspace Business Starter vs Standard vs Plus: which edition you need

**Business Starter** ({{PRICE:starter:annual}} per user per month on the annual plan) fits a team whose
files and mail fit in 30 GB per person, pooled, and who don't need to record meetings.
**Business Standard** ({{PRICE:standard:annual}}) adds 2 TB per person, Meet recording, noise
cancellation and meetings of 150, eSignature and booking pages. **Business Plus**
({{PRICE:plus:annual}}) adds 5 TB per person, **Vault** to retain and search mail and files,
meetings of 500 with attendance tracking, and advanced endpoint management. Everyone in the
organisation has to be on the same edition, so decide for the whole team, in this order: storage,
then meetings, then retention. Prices are Google's euro list prices, excluding VAT.

## What each edition adds

| | Business Starter | Business Standard | Business Plus |
|---|---|---|---|
| Storage per user, pooled across the organisation | 30 GB | 2 TB | 5 TB |
| Gmail on your own domain | Yes | Yes, plus custom layouts and mail merge | As Standard, plus eDiscovery |
| Meet participants | 100 | 150 | 500 |
| Record and transcribe meetings to Drive | No | Yes | Yes |
| Noise cancellation in Meet | No | Yes | Yes |
| Attendance tracking in Meet | No | No | Yes |
| Shared drives | Yes | Yes, with advanced sharing and access controls | As Standard |
| Appointment booking | Basic, one booking page | Booking pages | As Standard |
| eSignature in Docs and PDFs | No | Yes | Yes |
| Gemini | In Gmail, and the Gemini app | Also in Meet, Chat, Docs, Sheets and Slides, with higher limits | As Standard |
| Attachment scanning in a sandbox (Security Sandbox) | No | Yes | Yes |
| Vault for retention and eDiscovery | No | No | Yes |
| Advanced endpoint management, Secure LDAP | No | No | Yes |
| Users | Up to {{MAX_USERS}} | Up to {{MAX_USERS}} | Up to {{MAX_USERS}} |

From Google's [Compare Business editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-business-editions)
and its [pricing page](https://workspace.google.com/intl/en_ie/pricing.html). 2-step verification,
security keys, password controls and the alert center are in all three. Above {{MAX_USERS}} users,
Google sells Enterprise editions only.

## What each edition costs

{{PRICE_TABLE}}

For a team of ten on the annual plan, that is {{COST:starter:annual:10:month}} a month on Starter,
{{COST:standard:annual:10:month}} on Standard and {{COST:plus:annual:10:month}} on Plus. Google's
standard list prices as of {{AS_OF}}; the [pricing guide](/google-workspace-pricing) has team costs up
to 50 users and a calculator, and [Flexible vs annual](/google-workspace-flexible-vs-annual-plan)
explains the two price columns.

## How to choose: three questions, in order

### 1. Does the organisation's storage fit?

Storage is pooled: every user adds their allowance to one shared pool, so ten Starter users share
300 GB, and one heavy user doesn't need a bigger edition as long as the total fits. To check, find your
license count under **Billing > Subscriptions**, multiply it by the edition's allowance, and compare it
with the total under **Storage** in the Admin console. Google gives exactly this check before a move
to Starter, and adds that extra pooled storage can be bought in 100 GB, 1 TB or 10 TB subscriptions
([Switch to Business Starter edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-starter-edition)).
If the total is close to the limit, choose the bigger edition: over the limit, Drive stops new uploads
and Gmail warns about sending and receiving.

### 2. Do you record meetings, or hold large ones?

Starter can't record or transcribe a meeting, and stops at 100 participants. If recordings, noise
cancellation or calls of more than 100 people are part of the work, that is Standard; 500 participants
or attendance tracking is Plus.

### 3. Must you keep or search mail and files for legal reasons?

**Vault**, Google's tool to retain, hold and search data for eDiscovery, is only in Plus among the
Business editions, together with advanced endpoint management (remote wipe, strong passcodes,
Windows device management) and Secure LDAP. A business that keeps mail for a set period or answers
legal holds with Google's own tools needs Vault, and so Plus or an Enterprise edition. If you are on
Plus and nobody in the domain has used Vault, ask whether you need it.

Standard is where most of the remaining differences sit: eSignature, booking pages, mail merge, Gemini
across Meet, Chat and the office apps, and migration from Exchange. Teams that need none of those, and
fit the storage, pay for Standard without using it.

## One edition for everyone

Business editions can't be mixed: Google states that everyone in the organisation gets the same
subscription, so you can't keep some users on Standard and move others to Plus
([Switch to Business Standard edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-standard-edition)).
The edition is a whole-team decision, and so is the saving: stepping down from Standard to Starter
saves the difference on every license. If only storage pushes you up, Google sells extra pooled
storage on every Business edition: compare its price with upgrading everyone.

## How to upgrade or downgrade

You need the Billing management privilege.

- **Upgrade:** **Billing > Buy or upgrade**, then **Upgrade** or **Switch** next to the edition, review
  the impact, choose a payment plan and click **Checkout**.
- **Downgrade:** **Billing > Subscriptions**, click your subscription, then **More > Downgrade** and
  the edition, review the impact, choose a payment plan and click **Checkout**.

Before you downgrade:

1. **On an annual plan, plan it for renewal.** Google allows a downgrade only after switching from the
   annual plan to Flexible, and offers no annual plan on the lower edition. After the free trial, that
   switch takes effect at renewal ([Flexible vs annual](/google-workspace-flexible-vs-annual-plan)).
2. **Check the storage** against the smaller edition, as above.
3. **Preserve Vault data** under retention rules or holds before leaving Plus. A feature you lose, such
   as Vault, comes back if you upgrade again within 51 days; after that you wait at least 85 days.
4. **Move devices to basic management** if you use advanced endpoint management, so enrolled phones
   keep access.
5. **Add-ons stay:** users with an add-on license keep it after the downgrade.

## Finding out whether a smaller edition fits

The storage figure and Vault use are both in Google's reports, and that is the check WorkspaceRadar's
free scan makes: it reads the domain's pooled storage use, and on Plus whether anyone used Vault in the
last 180 days, and tells you when the whole domain would fit a cheaper Business edition with 20% of
the storage to spare, and what that would save a month. What it can't measure, such as whether you record
meetings or hold calls of more than 100, it lists for you to confirm. It doesn't change your edition:
that stays your step in the Admin console. The same scan lists the
[licenses nobody uses](/unused-google-workspace-licenses), which you can drop before you compare.

{{CTA}}

## Questions

**Can different users have different Business editions?**
No. Everyone in the organisation gets the same Business subscription; Google doesn't let you keep some
users on Standard and others on Plus.

**Does Business Starter have shared drives?**
Yes. Google lists shared drive membership and creation in all three Business editions; Standard and
Plus add advanced sharing, access and storage controls.

**Can Business Starter record Google Meet calls?**
No. Recording and transcribing meetings to Drive start with Business Standard.

**Which edition includes Google Vault?**
Business Plus, among the Business editions. Starter and Standard don't include Vault.

**Can I downgrade from Business Standard to Starter on an annual plan?**
Only after switching the subscription to the Flexible plan, which after the free trial happens at your
renewal date. Plan the downgrade for renewal.

**What happens if our storage is over the limit after a downgrade?**
Google says no data is lost, but Drive blocks new uploads and new files, and Gmail warns about limits
on sending and receiving until you free up space or buy more.

Sources: Google Workspace Admin Help,
[Compare Business editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-business-editions),
[Switch to Business Starter edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-starter-edition)
and [Switch to Business Standard edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-standard-edition);
[Google Workspace pricing (Ireland)](https://workspace.google.com/intl/en_ie/pricing.html).
