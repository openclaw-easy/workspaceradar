package com.licencereclaim.guides

import com.licencereclaim.pricing.ListPricePlan

/**
 * The cost calculator on the pricing guides. Pure: query parameters in, cents out. Whole cents
 * throughout (no floating point near money, ArchitectureTest).
 */
object Calculator {

    /** Business editions can be bought for at most 300 users (Google's pricing page). */
    const val MAX_USERS = 300

    data class Input(val users: Int, val edition: Edition, val plan: ListPricePlan, val idle: Int)

    sealed interface Parsed {
        /** No parameters: show the empty form. */
        data object Empty : Parsed

        data class Valid(val input: Input) : Parsed

        /** Parameters were sent but don't make a valid question; [error] says which. */
        data class Invalid(val error: Error) : Parsed
    }

    enum class Error { USERS, IDLE, EDITION, PLAN }

    data class Result(
        val input: Input,
        val perUserMinor: Long,
        val monthlyMinor: Long,
        val yearlyMinor: Long,
        val idleMonthlyMinor: Long,
        val idleYearlyMinor: Long,
        /** On Flexible only: what the same users would save a year on an annual plan. */
        val annualPlanSavingYearlyMinor: Long?,
    )

    fun parse(params: Map<String, String?>): Parsed {
        val keys = listOf("users", "edition", "plan", "idle")
        if (keys.all { params[it].isNullOrBlank() }) return Parsed.Empty
        val users = params["users"]?.trim()?.toIntOrNull()?.takeIf { it in 1..MAX_USERS }
            ?: return Parsed.Invalid(Error.USERS)
        val edition = Edition.of(params["edition"]) ?: return Parsed.Invalid(Error.EDITION)
        val plan = when (params["plan"]) {
            "annual" -> ListPricePlan.ANNUAL
            "flexible" -> ListPricePlan.FLEXIBLE
            else -> return Parsed.Invalid(Error.PLAN)
        }
        val idleRaw = params["idle"]?.trim().orEmpty()
        val idle = if (idleRaw.isEmpty()) 0 else idleRaw.toIntOrNull()?.takeIf { it in 0..users } ?: return Parsed.Invalid(Error.IDLE)
        return Parsed.Valid(Input(users, edition, plan, idle))
    }

    fun compute(input: Input, prices: GuidePrices): Result {
        val price = prices.of(input.edition)
        val perUser = price.minor(input.plan)
        val monthly = perUser * input.users
        val idleMonthly = perUser * input.idle
        val annualSaving = if (input.plan == ListPricePlan.FLEXIBLE) (price.flexibleMinor - price.annualMinor) * input.users * 12 else null
        return Result(input, perUser, monthly, monthly * 12, idleMonthly, idleMonthly * 12, annualSaving)
    }
}
