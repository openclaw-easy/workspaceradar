package com.licencereclaim.savings

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The labels for the realisable figures, in the dashboard's own words (`Reconciliation.tsx`,
 * `atRenewalQualifier` in `lib/copy.ts`), for every surface outside the app that repeats them:
 * the PDF report and the change digest. Which figures a plan shows is decided here too, so no
 * surface can show a figure the customer's plan cannot realise (CLAUDE.md Risk 1).
 */
object SavingsLabels {

    val longDate: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

    fun showsThisMonth(planType: PlanType) = planType != PlanType.ANNUAL_COMMITMENT

    fun showsAtRenewal(planType: PlanType) = planType != PlanType.FLEXIBLE

    fun thisMonth(planType: PlanType): String =
        if (planType == PlanType.UNKNOWN) "Releasable this month, if you're on the Flexible plan" else "Releasable this month"

    fun atRenewal(renewalDate: LocalDate?, today: LocalDate): String = when {
        renewalDate == null -> "Releasable at renewal (renewal date unknown)"
        renewalDate.isBefore(today) ->
            "Releasable at renewal (the date you gave, ${renewalDate.format(longDate)}, has passed — add the next one in Settings)"
        else -> "Releasable at renewal (${renewalDate.format(longDate)})"
    }
}
