package com.licencereclaim.guides

import com.licencereclaim.legal.PublicPage.esc
import com.licencereclaim.pricing.ListPricePlan
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Everything on a guide that depends on its language: how money and dates are written, and the
 * words of the price table and the calculator. The prose itself is in the guide's markdown.
 */
enum class GuideLocale(val lang: String, private val locale: Locale, private val dateFormat: String) {
    EN("en-GB", Locale.UK, "d MMMM yyyy") {
        override fun money(minor: Long) = "€" + amount(minor)
    },
    DE("de", Locale.GERMANY, "d. MMMM yyyy") {
        override fun money(minor: Long) = amount(minor) + " €"
    },
    ;

    /** "€1,234.50" or "1.234,50 €". */
    abstract fun money(minor: Long): String

    protected fun amount(minor: Long): String {
        require(minor >= 0) { "a guide shows no negative amounts: $minor" }
        val sep = if (this == DE) ',' else '.'
        return String.format(locale, "%,d", minor / 100) + sep + "%02d".format(minor % 100)
    }

    fun date(date: LocalDate): String = date.format(DateTimeFormatter.ofPattern(dateFormat, locale))

    /** "Published 13 October 2026 · Updated 15 October 2026", or just the first part when the two days are the same. */
    fun datesLine(published: LocalDate, updated: LocalDate): String {
        val first = if (this == DE) "Veröffentlicht am ${date(published)}" else "Published ${date(published)}"
        if (updated == published) return first
        return first + if (this == DE) " · Aktualisiert am ${date(updated)}" else " · Updated ${date(updated)}"
    }

    fun planName(plan: ListPricePlan): String = when (plan) {
        ListPricePlan.ANNUAL -> if (this == DE) "Jahresvertrag" else "Annual plan"
        ListPricePlan.FLEXIBLE -> if (this == DE) "Flexibler Tarif" else "Flexible plan"
    }

    fun priceTable(prices: GuidePrices): String = buildString {
        val (edition, annual, flexible, saving) = if (this@GuideLocale == DE) {
            listOf("Edition", "Jahresvertrag", "Flexibler Tarif", "Ersparnis mit Jahresvertrag")
        } else {
            listOf("Edition", "Annual plan", "Flexible plan", "Saving on annual")
        }
        val perUser = if (this@GuideLocale == DE) "pro Nutzer und Monat" else "per user per month"
        val perYear = if (this@GuideLocale == DE) "pro Nutzer und Jahr" else "per user per year"
        append("<table>\n<thead><tr><th>$edition</th><th>$annual<br/><small>$perUser</small></th>")
        append("<th>$flexible<br/><small>$perUser</small></th><th>$annual<br/><small>$perYear</small></th><th>$saving</th></tr></thead>\n<tbody>\n")
        prices.editions.forEach {
            // Most invoices are annual, and "cost per user" searches want the yearly figure: 12 months of the annual rate.
            append("<tr><td>${esc(it.name)}</td><td>${money(it.annualMinor)}</td><td>${money(it.flexibleMinor)}</td><td>${money(it.annualMinor * 12)}</td>")
            val percent = prices.annualSavingPercent(it.edition)
            append("<td>${if (this@GuideLocale == DE) "$percent %" else "$percent%"}</td></tr>\n")
        }
        val enterprise = if (this@GuideLocale == DE) {
            "Enterprise-Editionen" to "kein öffentlicher Preis (Google: „Vertrieb kontaktieren“)"
        } else {
            "Enterprise editions" to "no public price (Google: \"contact sales\")"
        }
        append("<tr><td>${esc(enterprise.first)}</td><td colspan=\"4\">${esc(enterprise.second)}</td></tr>\n")
        append("</tbody>\n</table>\n")
    }

    /** The calculator: the form, filled with what was asked, and the answer or the error below it. */
    fun calculator(path: String, parsed: Calculator.Parsed, prices: GuidePrices): String = buildString {
        val input = (parsed as? Calculator.Parsed.Valid)?.input
        val t = text
        append("<form class=\"calc\" method=\"get\" action=\"$path#calculator\">\n")
        append("<label>${t.users}<input name=\"users\" type=\"number\" min=\"1\" max=\"${Calculator.MAX_USERS}\" required value=\"${input?.users ?: 10}\"/></label>\n")
        append("<label>${t.edition}<select name=\"edition\">")
        prices.editions.forEach {
            val selected = if ((input?.edition ?: Edition.STANDARD) == it.edition) " selected" else ""
            append("<option value=\"${it.edition.key}\"$selected>${esc(it.name)}</option>")
        }
        append("</select></label>\n")
        append("<label>${t.plan}<select name=\"plan\">")
        listOf(ListPricePlan.ANNUAL to "annual", ListPricePlan.FLEXIBLE to "flexible").forEach { (plan, key) ->
            val selected = if ((input?.plan ?: ListPricePlan.ANNUAL) == plan) " selected" else ""
            append("<option value=\"$key\"$selected>${planName(plan)}</option>")
        }
        append("</select></label>\n")
        append("<label>${t.idle}<input name=\"idle\" type=\"number\" min=\"0\" max=\"${Calculator.MAX_USERS}\" value=\"${input?.idle ?: 0}\"/></label>\n")
        append("<button type=\"submit\">${t.submit}</button>\n</form>\n")
        when (parsed) {
            Calculator.Parsed.Empty -> {}
            is Calculator.Parsed.Invalid -> append("<div class=\"error\" role=\"alert\"><p>${t.error(parsed.error)}</p></div>\n")
            is Calculator.Parsed.Valid -> append(result(Calculator.compute(parsed.input, prices), prices))
        }
    }

    private fun result(r: Calculator.Result, prices: GuidePrices): String = buildString {
        val name = esc(prices.of(r.input.edition).name)
        append("<div class=\"result\" role=\"status\">\n")
        append("<p>${text.total(r.input.users, name, planName(r.input.plan), money(r.perUserMinor), money(r.monthlyMinor), money(r.yearlyMinor))}</p>\n")
        if (r.input.idle > 0) {
            append("<p>${text.idle(r.input.idle, r.input.plan, money(r.idleMonthlyMinor), money(r.idleYearlyMinor))}</p>\n")
        }
        r.annualPlanSavingYearlyMinor?.takeIf { it > 0 }?.let { append("<p>${text.switchToAnnual(money(it))}</p>\n") }
        append("<p class=\"hint\">${text.footnote(date(prices.asOf))}</p>\n")
        append("</div>\n")
    }

    private val text: Text get() = if (this == DE) Text.DE else Text.EN

    /** The calculator's sentences. Each takes already-formatted, already-escaped values. */
    private enum class Text(
        val users: String,
        val edition: String,
        val plan: String,
        val idle: String,
        val submit: String,
    ) {
        EN("Users", "Edition", "Plan", "Unused licenses", "Calculate") {
            override fun error(e: Calculator.Error) = when (e) {
                Calculator.Error.USERS -> "Enter between 1 and ${Calculator.MAX_USERS} users: Business editions stop at ${Calculator.MAX_USERS}."
                Calculator.Error.IDLE -> "Unused licenses can't be more than the number of users."
                Calculator.Error.EDITION, Calculator.Error.PLAN -> "Choose an edition and a plan from the lists."
            }
            override fun total(users: Int, edition: String, plan: String, perUser: String, monthly: String, yearly: String) =
                "<strong>$users × $edition</strong> on the ${plan.lowercase()}: $perUser per user, " +
                    "<strong>$monthly a month</strong>, $yearly a year, excluding VAT."
            override fun idle(idle: Int, plan: ListPricePlan, monthly: String, yearly: String) =
                if (plan == ListPricePlan.FLEXIBLE) {
                    "Your $idle unused ${if (idle == 1) "license costs" else "licenses cost"} <strong>$monthly a month</strong> " +
                        "($yearly a year). On the Flexible plan you can remove them now, and the next bill is lower."
                } else {
                    "Your $idle unused ${if (idle == 1) "license costs" else "licenses cost"} <strong>$yearly a year</strong>. " +
                        "On an annual plan you can't reduce licenses mid-term: plan to drop them at renewal."
                }
            override fun switchToAnnual(yearly: String) =
                "The same users on an annual plan would cost $yearly a year less, in exchange for a one-year commitment."
            override fun footnote(asOf: String) =
                "Google's standard list prices in euros as of $asOf, not promotional prices. Your invoice can differ " +
                    "(reseller discounts, older contracts)."
        },
        DE("Nutzer", "Edition", "Tarif", "Ungenutzte Lizenzen", "Berechnen") {
            override fun error(e: Calculator.Error) = when (e) {
                Calculator.Error.USERS -> "Bitte 1 bis ${Calculator.MAX_USERS} Nutzer eingeben: Business-Editionen enden bei ${Calculator.MAX_USERS}."
                Calculator.Error.IDLE -> "Es kann nicht mehr ungenutzte Lizenzen als Nutzer geben."
                Calculator.Error.EDITION, Calculator.Error.PLAN -> "Bitte Edition und Tarif aus den Listen wählen."
            }
            override fun total(users: Int, edition: String, plan: String, perUser: String, monthly: String, yearly: String) =
                "<strong>$users × $edition</strong> im Tarif „$plan“: $perUser pro Nutzer, " +
                    "<strong>$monthly im Monat</strong>, $yearly im Jahr, zzgl. MwSt."
            override fun idle(idle: Int, plan: ListPricePlan, monthly: String, yearly: String) =
                if (plan == ListPricePlan.FLEXIBLE) {
                    "${if (idle == 1) "Ihre ungenutzte Lizenz kostet" else "Ihre $idle ungenutzten Lizenzen kosten"} " +
                        "<strong>$monthly im Monat</strong> ($yearly im Jahr). Im flexiblen Tarif können Sie sie sofort entfernen; " +
                        "die nächste Rechnung sinkt."
                } else {
                    "${if (idle == 1) "Ihre ungenutzte Lizenz kostet" else "Ihre $idle ungenutzten Lizenzen kosten"} " +
                        "<strong>$yearly im Jahr</strong>. Im Jahresvertrag lässt sich die Lizenzzahl nicht während der Laufzeit " +
                        "senken: Planen Sie die Reduzierung zur Verlängerung."
                }
            override fun switchToAnnual(yearly: String) =
                "Dieselben Nutzer kosten im Jahresvertrag $yearly weniger im Jahr, bei einem Jahr Bindung."
            override fun footnote(asOf: String) =
                "Googles Standard-Listenpreise in Euro, Stand $asOf, ohne Aktionspreise. Ihre Rechnung kann abweichen " +
                    "(Rabatte über Reseller, ältere Verträge)."
        },
        ;

        abstract fun error(e: Calculator.Error): String
        abstract fun total(users: Int, edition: String, plan: String, perUser: String, monthly: String, yearly: String): String
        abstract fun idle(idle: Int, plan: ListPricePlan, monthly: String, yearly: String): String
        abstract fun switchToAnnual(yearly: String): String
        abstract fun footnote(asOf: String): String
    }
}
