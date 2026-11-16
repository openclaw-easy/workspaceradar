---
path: /google-workspace-flexible-vs-annual-plan
lang: en-GB
type: TechArticle
title: Google Workspace Flexible vs annual plan: which costs less
description: Google Workspace Flexible vs annual plan in euros: when each costs less, how to switch, what happens at renewal, and how to renew with fewer licenses.
updated: 2026-11-16
cta: See which idle licenses to drop at renewal, free
published: 2026-11-16
---

# Google Workspace Flexible vs annual plan: which costs less, and how to switch

Google Workspace's **annual plan** (Google calls it the Annual/Fixed-Term Plan) is about
{{SAVING:standard}}% cheaper per user than the **Flexible Plan**: Business Standard costs
{{PRICE:standard:annual}} a month on the annual plan against {{PRICE:standard:flexible}} on Flexible.
In return you commit to a number of licenses for a year: you can add licenses, but you can't remove
them until the renewal date, and cancelling early still costs the whole commitment. The Flexible Plan
bills each month for the user accounts you have, and you can cancel at any time. So the annual plan
costs less unless, averaged over the year, more than about {{SAVING:standard}}% of the licenses you
would commit to sit unused. You can move from Flexible to annual at any time; from annual to Flexible
only during the free trial or at renewal.

## The two plans side by side

| | Flexible Plan | Annual/Fixed-Term Plan |
|---|---|---|
| Commitment | None | One year, for the licenses bought at the start of the contract |
| Price per user | Higher | About {{SAVING:standard}}% lower |
| Billing | Monthly, for the accounts you had that month | Monthly or yearly, depending on your region and how you bought it |
| Adding users | Any time | Any time, which raises the commitment |
| Removing users | Any time; the next bill is lower | Only at renewal; until then you pay for every license you bought |
| Cancelling | Any time, no penalty | You pay the full commitment, even if you cancel early |
| Google recommends it for | A workforce that changes, such as seasonal staff | A constant or growing workforce |

All from Google's
[comparison of the two payment plans](https://knowledge.workspace.google.com/admin/billing/compare-flexible-and-annual-fixed-term-payment-plans).
Multi-year terms go through Google's sales team.

## The prices on each plan

{{PRICE_TABLE}}

Google's standard list prices in euros, excluding VAT, as of {{AS_OF}}, from
[Google's Ireland pricing page](https://workspace.google.com/intl/en_ie/pricing.html). The
[pricing guide](/google-workspace-pricing) has team costs and a calculator.

## Which plan costs less: the break-even

The annual plan charges every committed license for twelve months, used or not. Flexible charges for
the accounts you actually hold each month. Compare the two for ten Business Standard licenses over a
year:

| What you pay for over the year | Cost per year |
|---|---|
| Annual plan, 10 licenses committed | {{COST:standard:annual:10:year}} |
| Flexible, 10 users all year | {{COST:standard:flexible:10:year}} |
| Flexible, 9 users on average | {{COST:standard:flexible:9:year}} |
| Flexible, 8 users on average | {{COST:standard:flexible:8:year}} |

A team that needs all ten licenses all year pays less on the annual plan. A team that commits to ten
but averages eight, because people leave and seasonal staff come and go, pays less on Flexible. The
line sits about {{SAVING:standard}}% below the committed number.

Two things move the line in practice:

- **Idle licenses count as used.** A leaver left suspended, or a mailbox nobody opens, costs a full
  license on both plans. Removing those first lowers the number you need to commit to, and that
  usually saves more than changing the plan.
- **Headcount that only grows suits the annual plan.** You can add licenses mid-term on the annual plan
  at the same rate; it is shrinking that you can't do until renewal.

## How to switch from Flexible to the annual plan

You can do this at any time. You need the Billing management privilege.

1. In the Admin console, open **Billing > Subscriptions** and click your subscription.
2. Under **Payment plan**, click **Change payment plan**.
3. Click **Review Pricing Details**, check the terms and the annual price, and change **Total users**
   if you want to commit to a different number.
4. Click **Checkout**.

Google's steps for this switch say it needs an annual upfront payment
([Manage your payment plan and renewal](https://knowledge.workspace.google.com/admin/billing/manage-your-payment-plan-and-renewal)).
Before committing, settle the users you don't need: whatever number you enter is the number you pay
for until the next renewal.

## How to switch from the annual plan to Flexible

- **During the free trial:** the same **Change payment plan** steps; the switch takes effect before
  paid service starts.
- **After the trial:** the switch takes effect on your **renewal date**, and Google charges the
  remaining balance of the annual commitment. In **Billing > Subscriptions**, open your subscription,
  find the renewal date under **Plan renewal**, click **Change renewal settings**, choose
  **Switch to the flexible payment plan** and click **Save**. Do it before the renewal date.

There is no way to leave the annual commitment early by switching plans: the switch waits for the end
of the term.

## What happens at renewal

- **If you do nothing,** the subscription renews for another year, with the commitment for all its
  licenses ([Renew your Annual/Fixed-Term Plan contract](https://knowledge.workspace.google.com/admin/billing/renew-your-annual-fixed-term-plan-contract)).
- **Google reminds you** 30 days and 3 days before the renewal date. It calculates the contract's
  start date in Pacific Time, whatever your time zone.
- **To renew with fewer licenses,** open your subscription in **Billing > Subscriptions**, click
  **Change** next to **Renewal options**, choose **Auto-renew my contract with fewer licenses** and
  click **Save**. Then, before the renewal date, delete the accounts you no longer pay for, or move them
  to an Archived User or Cloud Identity license. On the renewal date the commitment is set to the
  number of user accounts you have that day
  ([Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses)).
- **To move to Flexible,** choose **Switch to the flexible payment plan** before the date, as above.
- **If you opt out of renewing,** Google suspends the service; turning auto-renewal back on lifts the
  suspension.

So the renewal date is the one day a year an annual-plan customer can pay for fewer licenses, and the
accounts you hold that day decide the next year's bill. [Google Workspace license management](/google-workspace-license-management)
has the full reduction routine; [removing a license](/google-workspace-remove-license),
[deleting a user](/google-workspace-delete-user) and the
[Archived User license](/google-workspace-archived-user-license) cover each way out for one account.

## Changing edition on an annual plan

The commitment covers the edition too. Google's edition pages say you can **downgrade** (for example
from Business Standard to Business Starter) only after switching from the annual plan to Flexible, and
that the annual plan "isn't available when you downgrade to a lower-level edition"
([Switch to Business Starter edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-starter-edition)).
After the trial, that switch to Flexible takes effect at renewal, so a step down to a cheaper edition is
a renewal decision as well. **Upgrading** works at any time; from an annual plan paid yearly, Google
moves you to the annual plan with monthly payments and credits the unused balance.
[Starter vs Standard vs Plus](/google-workspace-starter-vs-standard-vs-plus) shows how to tell whether
a smaller edition would do.

## A checklist for the two months before renewal

1. **Find the date.** **Billing > Subscriptions**, your subscription, the renewal date.
2. **List the licenses nobody uses:** activity in Gmail, Drive and Chat over the last 90 days, not
   only the last sign-in ([how to find them](/unused-google-workspace-licenses)).
3. **Decide each one:** delete, archive, or keep.
4. **Check the edition:** if the organisation's pooled storage fits a smaller edition, a downgrade can
   go with the renewal.
5. **Choose the renewal option:** renew with fewer licenses, or switch to Flexible if your headcount
   will change a lot over the next year.
6. **Act before the date:** the accounts you hold on the renewal day are the ones you commit to.

## Doing the renewal list with WorkspaceRadar

Google's APIs don't say which payment plan a domain is on, so WorkspaceRadar asks you: you declare
Flexible or annual, and your renewal date, in its Settings. The free scan then marks each idle
license's cost as a saving now (Flexible) or at renewal (annual), and with a renewal date it builds a
renewal plan: the idle licenses to release, ordered by what each saves when you renew for fewer, with
the total. On an annual plan, if you enter how many licenses you pay for, it also shows the ones that
are paid for but assigned to no one, and what they cost a month. It changes nothing in your domain unless you approve that specific change.

{{CTA}}

## Questions

**Is the Google Workspace annual plan cheaper than Flexible?**
Per user, yes: about {{SAVING:standard}}% for Business Standard. Over a year it costs less only if you
use most of the licenses you commit to; a team that shrinks or has idle licenses can pay less on
Flexible.

**Can I switch from the annual plan to Flexible in the middle of the contract?**
You can set it up at any time, but after the free trial it takes effect on your renewal date, and you
pay the rest of the annual commitment.

**Can I reduce licenses on an annual plan?**
Not before renewal. Set the subscription to auto-renew with fewer licenses, and reduce the user
accounts before the renewal date; the new commitment is the number of accounts you hold that day.

**What happens if I cancel an annual plan early?**
Google states that you pay the full commitment, even if you cancel before the end of the term.

**Is the annual plan paid upfront?**
Google lists monthly or yearly payment for the annual plan, depending on your region and how you
bought it; its steps for switching from Flexible ask for an annual upfront payment.

**What happens if I do nothing at renewal?**
The subscription renews for another year with all its licenses. Google sends reminders 30 days and
3 days before.

Sources: Google Workspace Admin Help,
[Compare Flexible and Annual/Fixed-Term payment plans](https://knowledge.workspace.google.com/admin/billing/compare-flexible-and-annual-fixed-term-payment-plans),
[Manage your payment plan and renewal](https://knowledge.workspace.google.com/admin/billing/manage-your-payment-plan-and-renewal),
[Renew your Annual/Fixed-Term Plan contract](https://knowledge.workspace.google.com/admin/billing/renew-your-annual-fixed-term-plan-contract),
[Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses)
and [Switch to Business Starter edition](https://knowledge.workspace.google.com/admin/billing/switch-to-business-starter-edition);
[Google Workspace pricing (Ireland)](https://workspace.google.com/intl/en_ie/pricing.html).
