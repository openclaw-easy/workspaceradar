package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Mobile devices spec §2, ruling 1009: Google documents no enum values, so every spelling Radar may meet is normalised, the rest UNKNOWN. */
class MobileDeviceParsingTest {
    @Test
    fun `types, in Google's spellings and the search operators'`() {
        mapOf(
            "ANDROID" to DeviceType.ANDROID, "android" to DeviceType.ANDROID, "IOS_SYNC" to DeviceType.IOS, "ios" to DeviceType.IOS,
            "GOOGLE_SYNC" to DeviceType.GOOGLE_SYNC, "googlesync" to DeviceType.GOOGLE_SYNC, "WINDOWS_PHONE" to DeviceType.WINDOWS,
            "WINDOWS_MOBILE" to DeviceType.WINDOWS, "BLACKBERRY" to DeviceType.OTHER, "" to DeviceType.OTHER, null to DeviceType.OTHER,
        ).forEach { (raw, want) -> assertThat(MobileDeviceParsing.type(raw)).describedAs("$raw").isEqualTo(want) }
    }

    @Test
    fun `statuses, wiped and being wiped told apart from everything that keeps the account`() {
        mapOf(
            "APPROVED" to DeviceStatus.APPROVED, "approved" to DeviceStatus.APPROVED, "PENDING" to DeviceStatus.PENDING,
            "ACCOUNT_PENDING" to DeviceStatus.PENDING, "BLOCKED" to DeviceStatus.BLOCKED, "WIPING" to DeviceStatus.WIPING,
            "ACCOUNT_WIPING" to DeviceStatus.WIPING, "WIPED" to DeviceStatus.WIPED, "account_wiped" to DeviceStatus.WIPED,
            "UNPROVISIONED" to DeviceStatus.UNPROVISIONED, "DEVICE_LOST" to DeviceStatus.UNKNOWN, null to DeviceStatus.UNKNOWN,
        ).forEach { (raw, want) -> assertThat(MobileDeviceParsing.status(raw)).describedAs("$raw").isEqualTo(want) }
    }

    @Test
    fun `compromised, with undetected never read as either answer`() {
        mapOf(
            "Compromise detected" to DeviceCompromised.COMPROMISED, "COMPROMISED" to DeviceCompromised.COMPROMISED, "compromised" to DeviceCompromised.COMPROMISED,
            "No compromise detected" to DeviceCompromised.NOT_COMPROMISED, "uncompromised" to DeviceCompromised.NOT_COMPROMISED,
            "NOT_COMPROMISED" to DeviceCompromised.NOT_COMPROMISED, "Undetected" to DeviceCompromised.UNKNOWN, "undetected" to DeviceCompromised.UNKNOWN,
            "" to DeviceCompromised.UNKNOWN, null to DeviceCompromised.UNKNOWN, "maybe" to DeviceCompromised.UNKNOWN,
        ).forEach { (raw, want) -> assertThat(MobileDeviceParsing.compromised(raw)).describedAs("$raw").isEqualTo(want) }
    }

    @Test
    fun `encryption, with not encrypted never mistaken for encrypted`() {
        mapOf(
            "Encrypted" to DeviceEncryption.ENCRYPTED, "ENCRYPTED" to DeviceEncryption.ENCRYPTED, "Not Encrypted" to DeviceEncryption.NOT_ENCRYPTED,
            "not_encrypted" to DeviceEncryption.NOT_ENCRYPTED, "Unencrypted" to DeviceEncryption.NOT_ENCRYPTED, "Unsupported" to DeviceEncryption.UNSUPPORTED,
            "ENCRYPTION_UNSUPPORTED" to DeviceEncryption.UNSUPPORTED, null to DeviceEncryption.UNKNOWN, "x" to DeviceEncryption.UNKNOWN,
        ).forEach { (raw, want) -> assertThat(MobileDeviceParsing.encryption(raw)).describedAs("$raw").isEqualTo(want) }
    }

    @Test
    fun `ruling 1026 - model and OS lose control characters and are cut to 80, a blank one is absent`() {
        assertThat(MobileDeviceParsing.text("  Pixel\u0000 8\n ")).isEqualTo("Pixel 8")
        assertThat(MobileDeviceParsing.text("x".repeat(200))).hasSize(80)
        assertThat(MobileDeviceParsing.text("   ")).isNull()
        assertThat(MobileDeviceParsing.text(null)).isNull()
    }

    @Test
    fun `a last sync in Google's offset forms, and anything else absent`() {
        assertThat(MobileDeviceParsing.time("2013-06-05T17:30:04.325Z")).isEqualTo(Instant.parse("2013-06-05T17:30:04.325Z"))
        assertThat(MobileDeviceParsing.time("2010-04-05T17:30:04+01:00")).isEqualTo(Instant.parse("2010-04-05T16:30:04Z"))
        assertThat(MobileDeviceParsing.time("yesterday")).isNull()
        assertThat(MobileDeviceParsing.time("")).isNull()
    }

    @Test
    fun `a device with fields of the wrong kind reads as unknown, never throws`() {
        val node = ObjectMapper().readTree("""{"resourceId":5,"email":7,"model":{"x":1},"status":["APPROVED"],"lastSync":7}""")
        val d = MobileDeviceParsing.device(node)
        assertThat(d.resourceId).isNull()
        assertThat(d.emails).isEmpty()
        assertThat(d.model).isNull()
        assertThat(d.status).isEqualTo(DeviceStatus.UNKNOWN)
        assertThat(d.lastSyncAt).isNull()
    }

    @Test
    fun `review M-6 and N-8 - the record keeps fields by type, a lone address as one, objects never, own addresses as Google wrote them`() {
        val body = """{"mobiledevices":[{"email":"Lone@Outside.example","model":{"imei":"X-SECRET"},"os":["a","b"],"type":"ANDROID"},
            {"email":["Ann@D.example",{"x":1},"bob@other.example"],"status":"APPROVED"}]}"""
        val out = MobileDeviceParsing.forRecord(ObjectMapper(), body, setOf("ann@d.example"))
        assertThat(out).contains("\"***@outside.example\"", "\"Ann@D.example\"", "\"***@other.example\"", "\"type\":\"ANDROID\"", "\"status\":\"APPROVED\"")
            .doesNotContain("X-SECRET", "Lone", "\"os\"", "\"model\"", "\"x\"")
        assertThat(MobileDeviceParsing.device(ObjectMapper().readTree("""{"email":" Lone@Outside.example "}""")).emails).containsExactly("lone@outside.example")
    }

    @Test
    fun `the record of a page that is not an object is empty`() {
        assertThat(MobileDeviceParsing.forRecord(ObjectMapper(), "[1,2]")).isEqualTo("{}")
        assertThat(MobileDeviceParsing.forRecord(ObjectMapper(), "nope")).isEqualTo("{}")
    }
}
