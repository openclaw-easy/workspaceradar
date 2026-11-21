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
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Mobile devices spec §2, rulings 1002-1007: the masked GET, paging and its bounds, every failure path, the recorded body rebuilt. */
class HttpGoogleWorkspaceClientMobileDevicesTest {
    private lateinit var server: MockWebServer
    private val queue = ArrayDeque<MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val clock = AtomicReference(Instant.parse("2026-11-21T08:00:00Z"))
    private var onRequest: () -> Unit = {}

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun error(status: Int, reason: String) =
        json(status, """{"error":{"code":$status,"message":"secret $CANARY_EMAIL","errors":[{"reason":"$reason","message":"m $CANARY_EMAIL"}]}}""")

    private fun item(id: String, email: String = "a@d.example", extra: String = "") =
        """{"resourceId":"$id","email":["$email"],"model":"Pixel 8","os":"Android 15","type":"ANDROID","status":"APPROVED",
           "lastSync":"2026-11-18T10:00:00.000Z","deviceCompromisedStatus":"No compromise detected","encryptionStatus":"Encrypted"$extra}"""

    private fun page(vararg items: String, next: String? = null) =
        """{"kind":"admin#directory#mobiledevices","mobiledevices":[${items.joinToString(",")}]${next?.let { ",\"nextPageToken\":\"$it\"" } ?: ""}}"""

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                onRequest()
                return synchronized(queue) { queue.removeFirstOrNull() } ?: json(200, page())
            }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun answer(vararg r: MockResponse) = synchronized(queue) { queue.addAll(r) }

    private fun client(maxAttempts: Int = 2) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, status -> recorded += Triple(endpoint, body, status) },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = maxAttempts, baseBackoffMs = 1L, now = { clock.get() },
    )

    @Test
    fun `asks GET devices-mobile with FULL, the mask and 100 a page, and follows the page token`() {
        answer(json(200, page(item("r1"), next = "p2")), json(200, page(item("r2", "B@D.example"))))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(l.state).isEqualTo(MobileDeviceReadState.READ)
        assertThat(l.pages).isEqualTo(2)
        assertThat(l.devices.map { it.resourceId }).containsExactly("r1", "r2")
        assertThat(l.devices[1].emails).containsExactly("b@d.example")
        assertThat(asked).hasSize(2).allSatisfy { r ->
            val url = r.requestUrl!!
            assertThat(r.method).isEqualTo("GET")
            assertThat(url.encodedPath).isEqualTo("/admin/directory/v1/customer/my_customer/devices/mobile")
            assertThat(url.queryParameter("projection")).isEqualTo("FULL")
            assertThat(url.queryParameter("maxResults")).isEqualTo("100")
            assertThat(url.queryParameter("fields")).isEqualTo(MobileDeviceRead.FIELDS)
        }
        assertThat(asked[0].requestUrl!!.queryParameter("pageToken")).isNull()
        assertThat(asked[1].requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
        val d = l.devices[0]
        assertThat(d.type).isEqualTo(DeviceType.ANDROID)
        assertThat(d.status).isEqualTo(DeviceStatus.APPROVED)
        assertThat(d.compromised).isEqualTo(DeviceCompromised.NOT_COMPROMISED)
        assertThat(d.encryption).isEqualTo(DeviceEncryption.ENCRYPTED)
        assertThat(d.lastSyncAt).isEqualTo(Instant.parse("2026-11-18T10:00:00Z"))
    }

    @Test
    fun `ruling 1003 - the recorded body keeps only the allowed fields, even when Google ignores the mask, and never the resource id`() {
        answer(json(200, page(item("r-secret", extra = ""","imei":"$CANARY_IMEI","serialNumber":"$CANARY_SERIAL","wifiMacAddress":"aa:bb","networkOperator":"Op","otherAccountsInfo":["x@gmail.com"]"""))))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET, setOf("a@d.example"))
        assertThat(l.devices).hasSize(1)
        val body = recorded.single().second
        assertThat(recorded.single().first).isEqualTo("mobiledevices.list")
        assertThat(body).contains("Pixel 8", "a@d.example").doesNotContain(CANARY_IMEI, CANARY_SERIAL, "aa:bb", "Op\"", "x@gmail.com", "r-secret", "resourceId")
        assertThat(l.devices.single().toString()).doesNotContain(CANARY_IMEI, CANARY_SERIAL)
    }

    @Test
    fun `ruling 1028 - an owner address that is none of the scan's users is recorded as its domain only, and still parsed in full`() {
        answer(json(200, page(item("r1", "a@d.example"), item("r2", "Outside.Person@Other.example"))))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET, setOf("a@d.example"))
        assertThat(l.devices.map { it.emails.single() }).containsExactly("a@d.example", "outside.person@other.example")
        val body = recorded.single().second
        assertThat(body).contains("\"a@d.example\"", "\"***@other.example\"").doesNotContainIgnoringCase("outside.person")
        assertThat(MobileDeviceParsing.maskAddress(" X@Y.example ", setOf("x@y.example"))).describedAs("as Google wrote it, trimmed").isEqualTo("X@Y.example")
        assertThat(MobileDeviceParsing.maskAddress("nobody", emptySet())).isEqualTo("***@")
    }

    @Test
    fun `a device listed twice across pages is counted once, a device without an id is kept`() {
        answer(json(200, page(item("r1"), next = "p2")), json(200, page(item("r1"), """{"email":["c@d.example"]}""")))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(l.devices).hasSize(2)
        val bare = l.devices.single { it.resourceId == null }
        assertThat(bare.status).isEqualTo(DeviceStatus.UNKNOWN)
        assertThat(bare.type).isEqualTo(DeviceType.OTHER)
        assertThat(bare.lastSyncAt).isNull()
        assertThat(bare.model).isNull()
    }

    @Test
    fun `an empty answer is READ with no device, never a failure`() {
        answer(json(200, """{"kind":"admin#directory#mobiledevices"}"""))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(l.state).isEqualTo(MobileDeviceReadState.READ)
        assertThat(l.devices).isEmpty()
    }

    @Test
    fun `ruling 1007 - failures on the first page are UNREAD with a code only, and nothing from Google's message`() {
        fun first(r: MockResponse): MobileDeviceListing { synchronized(queue) { queue.clear() }; answer(r, r, r); return client().getMobileDevices(MobileDeviceRead.BUDGET) }
        assertThat(first(error(403, "insufficientPermissions")).reason).isEqualTo(MobileDeviceRead.PERMISSION_DENIED)
        assertThat(first(error(401, "authError")).reason).isEqualTo(MobileDeviceRead.PERMISSION_DENIED)
        assertThat(first(error(403, "forbidden")).reason).isEqualTo("REFUSED:HTTP_403:forbidden")
        assertThat(first(error(400, "badRequest")).reason).isEqualTo(MobileDeviceRead.NOT_READABLE)
        assertThat(first(error(404, "notFound")).reason).isEqualTo(MobileDeviceRead.NOT_READABLE)
        assertThat(first(error(503, "backendError")).reason).isEqualTo(MobileDeviceRead.TRANSIENT_ERROR)
        assertThat(first(json(200, "not json")).reason).isEqualTo(MobileDeviceRead.UNREADABLE_RESPONSE)
        assertThat(first(json(200, """{"mobiledevices":{}}""")).reason).isEqualTo(MobileDeviceRead.UNREADABLE_RESPONSE)
        val l = first(error(403, "forbidden"))
        assertThat(l.state).isEqualTo(MobileDeviceReadState.UNREAD)
        assertThat(l.devices).isEmpty()
        assertThat(recorded.map { it.second }).noneMatch { CANARY_EMAIL in it }
    }

    @Test
    fun `a failure after the first page is PARTIAL with what was read`() {
        answer(json(200, page(item("r1"), next = "p2")), error(403, "forbidden"))
        val l = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(l.state).isEqualTo(MobileDeviceReadState.PARTIAL)
        assertThat(l.devices).hasSize(1)
        assertThat(l.reason).startsWith("REFUSED")
    }

    @Test
    fun `ruling 1006 - a repeated token stops the read, as does the page cap`() {
        answer(json(200, page(item("r1"), next = "same")), json(200, page(item("r2"), next = "same")))
        val repeated = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(repeated.state).isEqualTo(MobileDeviceReadState.PARTIAL)
        assertThat(repeated.reason).isEqualTo(MobileDeviceRead.REPEATED_TOKEN)
        assertThat(repeated.devices).hasSize(2)

        asked.clear()
        repeat(MobileDeviceRead.MAX_PAGES + 2) { i -> answer(json(200, page(item("c$i"), next = "t$i"))) }
        val capped = client().getMobileDevices(MobileDeviceRead.BUDGET)
        assertThat(asked).hasSize(MobileDeviceRead.MAX_PAGES)
        assertThat(capped.state).isEqualTo(MobileDeviceReadState.PARTIAL)
        assertThat(capped.reason).isEqualTo(MobileDeviceRead.PAGE_CAP)
        assertThat(capped.devices).hasSize(MobileDeviceRead.MAX_PAGES)
    }

    @Test
    fun `no request starts once the budget is spent`() {
        answer(json(200, page(item("r1"), next = "p2")), json(200, page(item("r2"), next = "p3")))
        onRequest = { clock.set(clock.get().plusSeconds(40)) }
        val l = client().getMobileDevices(Duration.ofSeconds(60))
        assertThat(asked).hasSize(2)
        assertThat(l.state).isEqualTo(MobileDeviceReadState.PARTIAL)
        assertThat(l.reason).isEqualTo(MobileDeviceRead.TIME_BUDGET)

        asked.clear()
        val none = client().getMobileDevices(Duration.ZERO)
        assertThat(asked).isEmpty()
        assertThat(none.state).isEqualTo(MobileDeviceReadState.UNREAD)
        assertThat(none.reason).isEqualTo(MobileDeviceRead.TIME_BUDGET)
    }

    @Test
    fun `the interface default answers NOT_SUPPORTED without throwing`() {
        val bare = object : GoogleWorkspaceClient by FixtureDomain.client {}
        val l = (bare as GoogleWorkspaceClient).getMobileDevices(Duration.ofSeconds(1))
        // FixtureDomain's fake does not override it: the interface default.
        assertThat(l.state).isEqualTo(MobileDeviceReadState.UNREAD)
        assertThat(l.reason).isEqualTo(MobileDeviceRead.NOT_SUPPORTED)
    }

    companion object {
        const val CANARY_EMAIL = "canary-person@secret.example"
        const val CANARY_IMEI = "356938035643809"
        const val CANARY_SERIAL = "SERIAL-CANARY-77"
    }
}
