<!--
Final since 2026-10-05; not legal advice, and not reviewed by a lawyer. The defaults chosen are
listed in docs/legal/README.md. Product claims (acts only on your approval, estimates,
provenance) are the product's own rules in CLAUDE.md §8 and must stay true in code.
§1 and §4 revised 2026-10-28 for the agent, and 2026-10-31 when approved actions shipped.
§4 revised 2026-11-03: disconnecting ends an overdue subscription at once (rulings 47 and 79).
§1 revised 2026-11-12: names the security facts the app reports (landing wording 5447d68).
§4 revised 2026-11-12: Google refusing our access for 7 days ends billing as a disconnect does (billing audit, scan/WithdrawnGrantBilling).
§2 price wording and the §3 employee-information and works-council duty revised 2026-10-02
after the pre-launch audit; see docs/legal/README.md.
§4 fees, §7 and §8 revised for the paid plan (docs/superpowers/specs/2026-10-10-billing-design.md); see docs/legal/README.md.
-->

# Terms of Service

**{{PRODUCT_NAME}}** · Last updated: 12 November 2026

These terms are an agreement between **{{LEGAL_ENTITY_NAME}}**, {{LEGAL_ENTITY_ADDRESS}}
("we"), and the organisation whose Google Workspace domain is connected to {{PRODUCT_NAME}}
("you"). The person who connects the domain confirms they are authorised to accept these terms
for that organisation. The service is for businesses, not consumers.

## 1. What the service does

{{PRODUCT_NAME}} reads your Google Workspace directory, usage and audit reports and licence assignments.
From them, it identifies licences that appear to be unused and estimates what they cost, reports
account security facts such as 2-step verification, admin roles and mail forwarded outside your
domain, and its agent briefs you by email and proposes what to do. The security facts are what
Google reports, for you to review; they are not a security audit. **It changes nothing without your approval.** A licence is released, or put back, only when an administrator approves that specific proposal in the app; every change is
logged with Google's response. You remain responsible for each approval and for its effect on your
Google contract.

## 2. Figures are estimates, not advice

- **Prices.** Google does not tell apps what you pay. Unless you enter your own price, the cost
  of a licence is estimated from Google's published list price in the billing currency you set.
  Where we hold no list price in that currency, the licence is shown as unpriced, never
  converted from another currency. Each figure in the app is labelled as measured, a list-price
  estimate, or declared by you. Your invoice may differ, for example because of discounts,
  reseller pricing, or a payment plan other than the one the list price is published for.
- **Whether you can save it.** On an annual or commitment plan, Google usually does not let you
  reduce licences before renewal, so a saving may only be realisable then. The app shows savings
  realisable now and at renewal separately. It depends on the plan type you tell it.
- **Activity.** Activity is judged from Google's usage reports. These arrive with a delay of
  several days and cover a limited window. A person can be active in ways the reports do not
  show.

**You are responsible for deciding whether to remove any licence.** Check before you do.
Removing a licence can affect a person's access to their data.

## 3. Your responsibilities

You agree to:

- connect only a domain you are authorised to administer;
- have a lawful basis to let us process your users' data as described in our [Privacy Policy](/privacy)
  and [Data Processing Agreement](/dpa), which form part of these
  terms;
- inform your employees and other users about the analysis, as Art. 13 and 14 GDPR require of
  you as controller;
- obtain any consent or agreement your employees' representatives must give before you use the
  service, for example a works council's co-determination under §87(1) No. 6 of the German Works
  Constitution Act (BetrVG), since the service analyses how people use their accounts;
- not attempt to access another customer's data, disrupt the service, or reverse-engineer it
  beyond what the law allows.

## 4. Fees

Finding your number is free: connecting your domain, one full scan every 30 days, the savings
figure, the seat list and the evidence behind each figure.

**{{PRODUCT_NAME}} Paid** adds scans at any time, weekly rescans with the agent's weekly briefing by email,
approved actions (the app releases a licence when you approve that specific
change; undoing one is never a paid feature), the history, the AI seats view and the exports (the seat list and the renewal plan as CSV, the savings
report as PDF). Per connected domain it costs:

| Size | Monthly | Yearly |
|---|---|---|
| Small: up to 25 licensed users | €5.00 | €50.00 |
| Business: 26 or more licensed users | €15.00 | €150.00 |

Prices include any VAT that applies. Licensed users are the users holding at least one Google
Workspace licence in your latest finished scan, suspended users included, since Google bills them
too.

- **When charges start.** No earlier than the date the app shows at least 30 days in advance, and
  nothing is charged without your explicit order at checkout.
- **Who sells it.** You buy the paid plan through Stripe's Managed Payments. The merchant of
  record, shown at checkout and on your receipt, is Link, Stripe's checkout service: it takes the
  payment, charges any tax due, sends receipts and invoices, and lets you manage or cancel the
  subscription at link.com. Card statements show LINK.COM* followed by {{PRODUCT_NAME}}.
- **Renewal.** The subscription renews automatically every month or every year until it is
  cancelled.
- **Size changes.** If your domain moves between Small and Business, the new price applies from
  your next renewal; the period already paid keeps its price.
- **Cancelling.** You can cancel at any time in **Settings → Manage subscription**, or on
  link.com. Paid features stay on until the end of the period already paid, and nothing more is
  charged. Disconnecting your domain cancels the subscription in the same way, except that a
  subscription with an overdue payment ends at once. The same happens if Google refuses our access
  at every check over 7 days, for example because the app was removed in your Google Admin console;
  your data is kept, and connecting again lets you renew.
- **Refunds.** There is no refund for the unused part of a period, except where the law or the
  merchant of record's terms give one.
- **Price changes** are shown in the app at least 30 days before they apply to your next renewal.

## 5. Your data

Your data remains yours. We use it only to provide the service, as described in the Privacy
Policy and the Data Processing Agreement. You can delete all your Workspace data at any time in
**Settings → Disconnect this domain**.

## 6. Availability and changes

We aim to keep the service available, but we do not guarantee uninterrupted operation. It also
depends on Google's APIs, which we do not control. We may change or discontinue features.
If we discontinue the service, we will give at least 30 days' notice in the app.

## 7. Liability

We are liable without limitation for intent and gross negligence, for injury to life, body or
health, under the German Product Liability Act, and where we have given a guarantee.

For slight negligence we are liable only if we breach an essential obligation (one whose
fulfilment makes the proper performance of this agreement possible at all, and on which you may
regularly rely), and then only for the typical damage that was foreseeable when the agreement
was made. Otherwise, liability for slight negligence is excluded.

On the free plan, we are liable only for intent and gross negligence, except for injury
to life, body or health.

The savings figures are estimates based on Google's data and list prices (see the app). Decisions
to remove or keep a licence remain yours.

## 8. Ending the agreement

You can stop at any time by disconnecting your domain, which deletes all your Workspace data. We may suspend
or end access if you breach these terms or misuse the service. Ending a paid subscription does not end this agreement or delete your data: the free plan continues.

## 9. Changes to these terms

We will show material changes in the app at least 30 days before they take effect.
If you continue to use the service after that, you accept them.

## 10. Governing law

These terms are governed by the law of **the Federal Republic of Germany**, excluding the UN Convention on Contracts for
the International Sale of Goods. The courts of
**Erlangen, Germany** have jurisdiction, as far as the law allows.

## 11. Contact

{{LEGAL_ENTITY_NAME}} · {{LEGAL_ENTITY_ADDRESS}} · {{CONTACT_EMAIL}} · [Impressum](/impressum)
