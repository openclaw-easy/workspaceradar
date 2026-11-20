package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Spec §1.4: what `details` keeps, by whitelist, with outside addresses reduced to their domain. */
class AdminLogParametersTest {
    private fun p(name: String, value: String? = null, vararg multi: String) = AdminLogParameter(name, value, multi.toList())

    @Test
    fun `a data transfer keeps its app names from value or multiValue, each cut to 100, and nothing else`() {
        val multi = AdminLogParameters.details("CREATE_DATA_TRANSFER_REQUEST", listOf(
            p("USER_EMAIL", "a@x.test"), p("DESTINATION_USER_EMAIL", "b@x.test"), p("APPLICATION_NAME", null, "Drive and Docs", "Calendar"),
        ))
        assertThat(multi).isEqualTo(mapOf("apps" to listOf("Drive and Docs", "Calendar")))
        assertThat(AdminLogParameters.details("CREATE_DATA_TRANSFER_REQUEST", listOf(p("APPLICATION_NAME", "Drive and Docs"))))
            .isEqualTo(mapOf("apps" to listOf("Drive and Docs")))
        val long = AdminLogParameters.details("CREATE_DATA_TRANSFER_REQUEST", listOf(p("APPLICATION_NAME", "x".repeat(150))))
        @Suppress("UNCHECKED_CAST")
        val app = (long["apps"] as List<String>).single()
        assertThat(app).hasSize(100).endsWith("…")
    }

    @Test
    fun `mail routing and email monitors keep the outside domain, never the address`() {
        assertThat(AdminLogParameters.details("MAIL_ROUTING_DESTINATION_ADDED", listOf(p("USER_EMAIL", "a@x.test"), p("NEW_VALUE", "Boss.Private@Gmail.com"))))
            .isEqualTo(mapOf("destinationDomain" to "gmail.com"))
        assertThat(AdminLogParameters.details("MAIL_ROUTING_DESTINATION_REMOVED", listOf(p("OLD_VALUE", "boss@gmail.com"))))
            .isEqualTo(mapOf("destinationDomain" to "gmail.com"))
        assertThat(AdminLogParameters.details("CREATE_EMAIL_MONITOR", listOf(
            p("USER_EMAIL", "bob@x.test"), p("EMAIL_MONITOR_DEST_EMAIL", "watch@audit.outside.example"),
            p("END_DATE_TIME", "2026-12-31T00:00:00Z"), p("EMAIL_MONITOR_LEVEL_CHAT", "FULL_MESSAGE"),
        ))).isEqualTo(mapOf("destinationDomain" to "audit.outside.example", "endsAt" to "2026-12-31T00:00:00Z"))
        assertThat(AdminLogParameters.details("DELETE_EMAIL_MONITOR", listOf(p("EMAIL_MONITOR_DEST_EMAIL", "watch@audit.outside.example"))))
            .isEqualTo(mapOf("destinationDomain" to "audit.outside.example"))
    }

    @Test
    fun `a mailbox export keeps nothing of its search query, its range or its options`() {
        val kept = AdminLogParameters.details("REQUEST_MAILBOX_DUMP", listOf(
            p("USER_EMAIL", "small@x.test"), p("SEARCH_QUERY_FOR_DUMP", "from:boss secret"),
            p("BEGIN_DATE_TIME", "2026-01-01T00:00:00Z"), p("PACKAGE_CONTENT", "FULL_MESSAGE"),
        ))
        assertThat(kept).isEmpty()
    }

    @Test
    fun `a setting change keeps its application, name and scope, never its values, its edition or typed text`() {
        // As seen live 2026-11-19: a Gmail footer rule whose NEW_VALUE is a long HTML footer, logged once per edition.
        val kept = AdminLogParameters.details("CREATE_APPLICATION_SETTING", listOf(
            p("APPLICATION_NAME", "Gmail"), p("SETTING_NAME", "AppendFooter rules[0] append_footer_info"), p("OLD_VALUE", ""),
            p("NEW_VALUE", "<div>" + "footer ".repeat(400) + "approved.sender@partner.example</div>"), p("ORG_UNIT_NAME", "/Sales"),
            p("APPLICATION_EDITION", "business_starter_2021"), p("SETTING_DESCRIPTION", "typed by an admin"), p("USER_DEFINED_SETTING_NAME", "mine"),
        ))
        assertThat(kept).isEqualTo(mapOf("application" to "Gmail", "setting" to "AppendFooter rules[0] append_footer_info", "scope" to "/Sales"))
        assertThat(AdminLogParameters.details("CHANGE_EMAIL_SETTING", listOf(p("SETTING_NAME", "Footer"), p("NEW_VALUE", "y".repeat(200)))))
            .isEqualTo(mapOf("setting" to "Footer", "scope" to "DOMAIN"))
        val long = AdminLogParameters.details("ENFORCE_STRONG_AUTHENTICATION", listOf(p("NEW_VALUE", "y".repeat(200))))
        assertThat(long["newValue"] as String).hasSize(120).endsWith("…")
    }

    @Test
    fun `the super admin role is kept as a yes, never by its name, and any other role as nothing`() {
        // Live 2026-11-19: making a user super admin logged ASSIGN_ROLE with ROLE_NAME _SEED_ADMIN_ROLE, not GRANT_ADMIN_PRIVILEGE.
        assertThat(AdminLogParameters.details("ASSIGN_ROLE", listOf(p("USER_EMAIL", "a@x.test"), p("ROLE_NAME", "_SEED_ADMIN_ROLE"), p("ROLE_ASSIGNMENT_ID", "9"))))
            .isEqualTo(mapOf("superAdminRole" to true))
        assertThat(AdminLogParameters.details("UNASSIGN_ROLE", listOf(p("ROLE_NAME", "_SEED_ADMIN_ROLE")))).isEqualTo(mapOf("superAdminRole" to true))
        assertThat(AdminLogParameters.details("ASSIGN_ROLE", listOf(p("ROLE_NAME", "Help desk")))).isEmpty()
    }

    @Test
    fun `domain-wide delegation keeps the client and the scope count, and the scopes only when short`() {
        val short = AdminLogParameters.details("AUTHORIZE_API_CLIENT_ACCESS", listOf(
            p("API_CLIENT_NAME", "1234567890"), p("API_SCOPES", null, "https://www.googleapis.com/auth/admin.directory.user.readonly"), p("DOMAIN_NAME", "x.test"),
        ))
        assertThat(short).isEqualTo(mapOf(
            "client" to "1234567890", "scopeCount" to 1, "scopes" to "https://www.googleapis.com/auth/admin.directory.user.readonly",
        ))
        val many = AdminLogParameters.details("AUTHORIZE_API_CLIENT_ACCESS", listOf(
            p("API_CLIENT_NAME", "1234567890"), p("API_SCOPES", (1..6).joinToString(",") { "https://www.googleapis.com/auth/admin.scope$it" }),
        ))
        assertThat(many).isEqualTo(mapOf("client" to "1234567890", "scopeCount" to 6))
        assertThat(AdminLogParameters.details("ADD_APPLICATION", listOf(p("APP_ID", "55"), p("APPLICATION_NAME", "Zoom"), p("APPLICATION_ENABLED", "true"))))
            .isEqualTo(mapOf("application" to "Zoom"))
    }

    @Test
    fun `automatic licensing keeps the product, the SKU and the new setting`() {
        assertThat(AdminLogParameters.details("CHANGE_LICENSE_AUTO_ASSIGN", listOf(
            p("PRODUCT_NAME", "Google Workspace"), p("SKU_NAME", "Google Workspace Business Starter"), p("NEW_VALUE", "true"),
        ))).isEqualTo(mapOf("product" to "Google Workspace", "sku" to "Google Workspace Business Starter", "newValue" to "true"))
        assertThat(AdminLogParameters.details("UPDATE_DYNAMIC_LICENSE", listOf(p("PRODUCT_NAME", "Google Workspace"), p("OLD_VALUE", "OFF"), p("NEW_VALUE", "ON"), p("ORG_UNIT_NAME", "/Eng"))))
            .isEqualTo(mapOf("product" to "Google Workspace", "oldValue" to "OFF", "newValue" to "ON", "scope" to "/Eng"))
    }

    @Test
    fun `the scope is a group when Google names one, the org unit when it names one, and else the whole domain`() {
        val group = AdminLogParameters.details("ENFORCE_STRONG_AUTHENTICATION", listOf(p("OLD_VALUE", "false"), p("NEW_VALUE", "true"), p("GROUP_EMAIL", "team@x.test")))
        assertThat(group).isEqualTo(mapOf("oldValue" to "false", "newValue" to "true", "scope" to "GROUP"))
        assertThat(group.values.joinToString()).doesNotContain("team")
        assertThat(AdminLogParameters.details("UNBLOCK_ALL_THIRD_PARTY_API_ACCESS", listOf(p("ORG_UNIT_NAME", "/Eng")))).isEqualTo(mapOf("scope" to "/Eng"))
        assertThat(AdminLogParameters.details("ADD_TO_TRUSTED_OAUTH2_APPS", listOf(p("OAUTH2_APP_NAME", "Zoom"), p("APP_ID", "123"))))
            .isEqualTo(mapOf("appName" to "Zoom", "scope" to "DOMAIN"))
        assertThat(AdminLogParameters.details("CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS", listOf(p("ALLOWED_TWO_STEP_VERIFICATION_METHOD", "ONLY_SECURITY_KEY"))))
            .isEqualTo(mapOf("method" to "ONLY_SECURITY_KEY", "scope" to "DOMAIN"))
    }

    @Test
    fun `Gmail settings keep the setting name and scope only, and a role assignment keeps nothing`() {
        assertThat(AdminLogParameters.details("CHANGE_GMAIL_SETTING", listOf(p("SETTING_NAME", "SPAM"), p("OLD_VALUE", "a"), p("NEW_VALUE", "b"))))
            .isEqualTo(mapOf("setting" to "SPAM", "scope" to "DOMAIN"))
        assertThat(AdminLogParameters.details("ASSIGN_ROLE", listOf(p("USER_EMAIL", "a@x.test"), p("ROLE_NAME", "Help desk"), p("ROLE_ID", "7"), p("ORG_UNIT_NAME", "/Eng")))).isEmpty()
        assertThat(AdminLogParameters.details("GRANT_DELEGATED_ADMIN_PRIVILEGES", listOf(p("USER_EMAIL", "a@x.test"), p("NEW_VALUE", "something")))).isEmpty()
        assertThat(AdminLogParameters.details("SUSPEND_USER", listOf(p("USER_EMAIL", "a@x.test")))).isEmpty()
    }

    @Test
    fun `the activity time is RFC 3339 as Google sends it, or epoch seconds or milliseconds, and anything else is no time`() {
        // The form Google sent live on 2026-11-19, first.
        assertThat(AdminLogParameters.time("2026-11-12T10:07:47.011Z")).isEqualTo(Instant.parse("2026-11-12T10:07:47.011Z"))
        assertThat(AdminLogParameters.time("2026-10-01T10:00:00.000Z")).isEqualTo(Instant.parse("2026-10-01T10:00:00Z"))
        assertThat(AdminLogParameters.time("2026-10-01T12:00:00+02:00")).isEqualTo(Instant.parse("2026-10-01T10:00:00Z"))
        assertThat(AdminLogParameters.time("1759312800")).isEqualTo(Instant.ofEpochSecond(1_759_312_800))
        assertThat(AdminLogParameters.time("1759312800000")).isEqualTo(Instant.ofEpochMilli(1_759_312_800_000))
        listOf("yesterday", "", null).forEach { assertThat(AdminLogParameters.time(it)).describedAs("$it").isNull() }
    }

    @Test
    fun `an address loses its local part and keeps its domain in lower case`() {
        assertThat(AdminLogParameters.withoutLocalParts("send to Jane.Doe@Partner.Example now")).isEqualTo("send to ***@partner.example now")
        assertThat(AdminLogParameters.domainOf("x@Gmail.COM")).isEqualTo("gmail.com")
        assertThat(AdminLogParameters.domainOf("no address")).isNull()
    }
}
