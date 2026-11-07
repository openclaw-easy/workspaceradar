package com.licencereclaim.savings

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The labels for the realisable figures, in the dashboard's own words (`Reconciliation.tsx`,
 * `atRenewalQualifier` in `lib/copy.ts`), for every surface outside the app that repeats them:
 * the PDF report and the agent's emails. Which figures a plan shows is decided here too, so no
 * surface can show a figure the customer's plan cannot realise (CLAUDE.md Risk 1).
 */
object SavingsLabels {

    val longDate: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

    val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", Locale.UK)

    fun showsThisMonth(planType: PlanType) = planType != PlanType.ANNUAL_COMMITMENT

    fun showsAtRenewal(planType: PlanType) = planType != PlanType.FLEXIBLE

    fun thisMonth(planType: PlanType): String =
        if (planType == PlanType.UNKNOWN) "Releasable this month, if you're on the Flexible plan" else "Releasable this month"

    /**
     * Which plan the list-price estimate is priced at, and which way it errs for this tenant.
     * Since 2026-10-10 the price table holds both of Google's published rates: a FLEXIBLE tenant
     * is priced at the Flexible one and an ANNUAL_COMMITMENT tenant at the annual one, so for
     * both the estimate matches the declared plan. An UNKNOWN tenant is priced at the annual
     * rate, the lower one: if it is in fact on Flexible, the estimate understates cost and
     * saving -- the safe direction -- and declaring the plan fixes it.
     * Mirrors `listPriceNote` in `frontend/src/lib/copy.ts` word for word.
     */
    fun listPriceNote(planType: PlanType): String = when (planType) {
        PlanType.ANNUAL_COMMITMENT ->
            "Estimates use Google's annual-commitment list price, which matches the plan you declared."
        PlanType.FLEXIBLE ->
            "Estimates use Google's Flexible-plan list price, which matches the plan you declared."
        PlanType.UNKNOWN ->
            "Estimates use Google's annual-commitment list price. If you're on the Flexible plan, " +
                "the real amounts are likely higher than shown."
    }

    /** What a saving at renewal needs: Google renews for the user accounts you have unless told otherwise. */
    const val RENEW_FOR_FEWER = "if you renew for fewer licences"
    const val IF_FEWER = ", $RENEW_FOR_FEWER"

    fun atRenewal(renewalDate: LocalDate?, today: LocalDate): String = when {
        renewalDate == null -> "Releasable at renewal (renewal date unknown)"
        renewalDate.isBefore(today) ->
            "Releasable at renewal (the date you gave, ${renewalDate.format(longDate)}, has passed — add the next one in Settings)"
        else -> "Releasable at renewal (${renewalDate.format(longDate)})"
    } + IF_FEWER
}
