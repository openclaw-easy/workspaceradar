package com.licencereclaim.google

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Spec 2026-11-19 §3, ruling 176: each product read on its own, every page or nothing, unknown never "none". */
class HttpAddOnClientTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val asked = CopyOnWriteArrayList<String>()

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun assignment(user: String, product: String, sku: String, name: String) =
        """{"userId":"$user","productId":"$product","skuId":"$sku","skuName":"$name"}"""
    private fun answer(product: String, vararg responses: MockResponse) { answers.getOrPut(product) { ArrayDeque() }.addAll(responses) }

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path!!
                val product = request.requestUrl!!.encodedPath.removePrefix("/apps/licensing/v1/product/").substringBefore('/')
                return answers[product]?.removeFirstOrNull() ?: json(200, "{}")
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L,
    )

    @Test
    fun `reads every add-on product, following pagination, and keeps Google's sku names`() {
        answer("101038",
            json(200, """{"items":[${assignment("a@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}],"nextPageToken":"p2"}"""),
            json(200, """{"items":[${assignment("b@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}]}"""))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.assignments.map { it.userId }).containsExactlyInAnyOrder("a@ex.test", "b@ex.test", "c@ex.test")
        assertThat(listing.assignments.map { it.skuName }).contains("Google Voice Starter")
        assertThat(listing.readByProduct.values).containsOnly(AddOnRead.READ)
        assertThat(listing.readByProduct.keys).containsExactlyElementsOf(AddOnProducts.IDS)
        val appSheet = asked.filter { "/product/101038/" in it }
        assertThat(appSheet).hasSize(2)
        assertThat(appSheet[1]).contains("pageToken=p2")
        assertThat(asked).allSatisfy { assertThat(it).contains("customerId=C1").contains("fields=") }
    }

    @Test
    fun `a 400 or a 404 is not readable, a 403 is unread, and none of them is an empty product`() {
        answer("101005", json(400, """{"error":{"code":400,"message":"Invalid productId"}}"""))
        answer("101040", json(404, """{"error":{"code":404}}"""))
        answer("101036", json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.notReadableProducts).containsExactlyInAnyOrder("101005", "101040")
        assertThat(listing.unreadProducts).containsExactly("101036")
        assertThat(listing.reasonByProduct["101036"]).isEqualTo("PERMISSION_DENIED")
        assertThat(listing.assignments.map { it.productId }).containsExactly("101033")
    }

    @Test
    fun `a product that fails mid-listing keeps nothing of it, the ones before it are kept, and the ones after are not asked`() {
        answer("101038",
            json(200, """{"items":[${assignment("a@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}],"nextPageToken":"p2"}"""),
            json(503, "{}"), json(503, "{}"))
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")}]}"""))

        val listing = client().listAddOnAssignments()

        val after = AddOnProducts.IDS.dropWhile { it != "101038" }
        assertThat(listing.unreadProducts).containsExactlyInAnyOrderElementsOf(after)
        assertThat(after.map { listing.reasonByProduct[it] }).containsOnly("TRANSIENT_ERROR")
        assertThat(listing.readByProduct["101033"]).isEqualTo(AddOnRead.READ)
        assertThat(listing.assignments.map { it.productId }).containsExactly("101033")
        assertThat(asked).noneMatch { path -> after.drop(1).any { "/product/$it/" in path } }
    }

    @Test
    fun `a transient failure on the first product ends the stage after one product's retries, every product unread and none read`() {
        val first = AddOnProducts.IDS.first()
        answer(first, json(503, "{}"), json(503, "{}"))

        val listing = client().listAddOnAssignments()

        // maxAttempts = 2: one product's worth of requests, not twelve (final review I1).
        assertThat(asked).hasSize(2)
        assertThat(listing.readByProduct.keys).containsExactlyElementsOf(AddOnProducts.IDS)
        assertThat(listing.readByProduct.values).containsOnly(AddOnRead.UNREAD)
        assertThat(listing.reasonByProduct.values).containsOnly("TRANSIENT_ERROR")
        assertThat(listing.assignments).isEmpty()
    }

    @Test
    fun `a 400 or a 404 after a page was read is unread, not not-readable, as the product exists`() {
        answer("101038",
            json(200, """{"items":[${assignment("a@ex.test", "101038", "1010380002", "AppSheet Enterprise Standard")}],"nextPageToken":"p2"}"""),
            json(400, """{"error":{"code":400,"message":"Invalid pageToken"}}"""))
        answer("101040",
            json(200, """{"items":[${assignment("b@ex.test", "101040", "1010400001", "Chrome Enterprise Premium")}],"nextPageToken":"p2"}"""),
            json(404, """{"error":{"code":404}}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.unreadProducts).containsExactlyInAnyOrder("101038", "101040")
        assertThat(listing.notReadableProducts).isEmpty()
        assertThat(listing.reasonByProduct["101038"]).isEqualTo("HTTP_400")
        assertThat(listing.assignments).isEmpty()
    }

    @Test
    fun `a row that names another product than the one asked is never kept`() {
        answer("101033", json(200, """{"items":[${assignment("c@ex.test", "101033", "1010330003", "Google Voice Starter")},${assignment("d@ex.test", "Google-Apps", "1010020020", "Business Plus")}]}"""))

        val listing = client().listAddOnAssignments()

        assertThat(listing.assignments.map { it.userId }).containsExactly("c@ex.test")
    }

    @Test
    fun `the Workspace editions and the AI products are not asked again`() {
        client().listAddOnAssignments()
        assertThat(asked).noneMatch { "/product/Google-Apps/" in it || "/product/101047/" in it || "/product/101068/" in it }
    }
}
