package com.licencereclaim.google

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.springframework.web.client.RestClient
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * The HTTP half of the contract: same assertions as [GoogleClientContractTest], run against
 * MockWebServer serving canned payloads in real Google response shapes -- no network.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpGoogleWorkspaceClientContractTest : GoogleClientContractTest() {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: HttpGoogleWorkspaceClient

    private val dataDate = LocalDate.of(2026, 9, 16)
    private val noDataDate = LocalDate.of(2026, 9, 23)
    private val dataDateStr = dataDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
    private val noDataDateStr = noDataDate.format(DateTimeFormatter.ISO_LOCAL_DATE)

    @BeforeAll
    fun startServer() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.startsWith("/admin/directory/v1/users") ->
                        MockResponse().setResponseCode(200).setBody(USERS_BODY)
                    path.startsWith("/apps/licensing/v1/product/") ->
                        MockResponse().setResponseCode(200).setBody(LICENCES_BODY)
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/$dataDateStr") ->
                        MockResponse().setResponseCode(200).setBody(usageWithDataBody(dataDateStr))
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/$noDataDateStr") ->
                        MockResponse().setResponseCode(200).setBody(USAGE_EMPTY_BODY)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        httpClient = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(),
            accessToken = { "test-token" },
            customerId = "C123",
            adminBaseUrl = server.url("").toString().trimEnd('/'),
            licensingBaseUrl = server.url("").toString().trimEnd('/'),
        )
    }

    @AfterAll
    fun stopServer() {
        server.shutdown()
    }

    override fun client(): GoogleWorkspaceClient = httpClient
    override fun knownDateWithData(): LocalDate = dataDate
    override fun knownDateWithoutData(): LocalDate = noDataDate

    companion object {
        private val USERS_BODY = """
            {
              "kind": "admin#directory#users",
              "users": [
                {
                  "kind": "admin#directory#user",
                  "id": "1001",
                  "primaryEmail": "alice@fixture.example",
                  "suspended": false,
                  "archived": false,
                  "orgUnitPath": "/",
                  "creationTime": "2024-01-01T00:00:00.000Z",
                  "lastLoginTime": "2026-09-15T08:00:00.000Z"
                },
                {
                  "kind": "admin#directory#user",
                  "id": "1002",
                  "primaryEmail": "bob@fixture.example",
                  "suspended": false,
                  "archived": false,
                  "orgUnitPath": "/",
                  "creationTime": "2024-01-01T00:00:00.000Z",
                  "lastLoginTime": null
                }
              ]
            }
        """.trimIndent()

        private val LICENCES_BODY = """
            {
              "kind": "licensing#licenseAssignmentList",
              "items": [
                {
                  "kind": "licensing#licenseAssignment",
                  "userId": "Alice@fixture.example",
                  "productId": "Google-Apps",
                  "skuId": "1010020027",
                  "skuName": "Google Workspace Business Standard"
                },
                {
                  "kind": "licensing#licenseAssignment",
                  "userId": "bob@fixture.example",
                  "productId": "Google-Apps",
                  "skuId": "1010020027",
                  "skuName": "Google Workspace Business Standard"
                }
              ]
            }
        """.trimIndent()

        private fun usageWithDataBody(date: String) = """
            {
              "kind": "admin#reports#usageReports",
              "usageReports": [
                {
                  "kind": "admin#reports#usageReport",
                  "date": "$date",
                  "entity": {
                    "type": "USER_ACCOUNT",
                    "customerId": "C123",
                    "userEmail": "alice@fixture.example",
                    "profileId": "1001"
                  },
                  "parameters": [
                    { "name": "accounts:last_login_time", "datetimeValue": "${date}T08:00:00.000Z" }
                  ]
                }
              ]
            }
        """.trimIndent()

        private const val USAGE_EMPTY_BODY = """{ "kind": "admin#reports#usageReports", "usageReports": [] }"""
    }
}
