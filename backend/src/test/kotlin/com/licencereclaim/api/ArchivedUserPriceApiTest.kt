package com.licencereclaim.api

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

/** Spec §4.2, ruling 228: an Archived User price is only ever the admin's, offered for the editions the roster holds. */
class ArchivedUserPriceApiTest : ApiTestBase() {
    @Test
    fun `Settings offers an Archived User price for each edition held, price only, and takes no seat count for it`() {
        val (tenantId, _) = runFixtureScan("au-prices")
        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andReturn().response.contentAsString)
        val options = body["skus"].filter { it["archivedUserOption"].asBoolean() }
        // The fixture holds 1010020027, 1010020020 and 1010020025; Frontline (1010020030) has no Archived User SKU.
        assertThat(options.map { it["skuId"].asText() }).containsExactlyInAnyOrder("1010340005", "1010340001", "1010340003")
        assertThat(options).allSatisfy {
            assertThat(it["seatCount"].asInt()).isZero()
            assertThat(it["listPrice"]?.isNull ?: true).isTrue()
            assertThat(it["seatsDeclarable"].asBoolean()).isFalse()
        }
        assertThat(options.single { it["skuId"].asText() == "1010340005" }["skuName"].asText()).isEqualTo("Google Workspace Business Starter - Archived User")

        mockMvc.put("/api/v1/tenant/prices/1010340005") {
            signedIn(tenantId); contentType = MediaType.APPLICATION_JSON; content = """{"monthlyPriceMinor":400,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
        mockMvc.put("/api/v1/tenant/commitments/1010340005") {
            signedIn(tenantId); contentType = MediaType.APPLICATION_JSON; content = """{"seats":3}"""
        }.andExpect { status { isBadRequest() } }
        mockMvc.put("/api/v1/tenant/prices/1010340006") {
            signedIn(tenantId); contentType = MediaType.APPLICATION_JSON; content = """{"monthlyPriceMinor":400,"currency":"EUR"}"""
        }.andExpect { status { isBadRequest() } }

        val after = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andReturn().response.contentAsString)
        assertThat(after["skus"].single { it["skuId"].asText() == "1010340005" }["declaredPrice"]["minorUnits"].asLong()).isEqualTo(400)
    }

    @Test
    fun `the list and the price check read one rule, so an edition no longer held offers no Archived User price in either`() {
        val (tenantId, _) = runFixtureScan("au-one-rule")
        jdbc.sql("delete from seat_licence where tenant_id = ? and sku_id = '1010020020'").param(tenantId).update()
        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andReturn().response.contentAsString)
        assertThat(body["skus"].map { it["skuId"].asText() }).doesNotContain("1010340001")
        mockMvc.put("/api/v1/tenant/prices/1010340001") {
            signedIn(tenantId); contentType = MediaType.APPLICATION_JSON; content = """{"monthlyPriceMinor":400,"currency":"EUR"}"""
        }.andExpect { status { isBadRequest() } }
    }
}
