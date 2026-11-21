package com.licencereclaim.api.dto

import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.DeviceType
import com.licencereclaim.persistence.DeviceAccountState
import java.time.LocalDate

/** Mobile devices spec §6: what Security's "Phones and tablets" can say for one scan. */
enum class MobileDevicesState { OFF, OFFER, WAITING, PENDING, READ, PARTIAL, REFUSED, FAILED }

/**
 * `GET /api/v1/scans/{jobId}/mobile-devices`. Rows only for READ and PARTIAL. [grantUrl]: set for OFFER, and for REFUSED when the
 * scope is no longer held. [readOn]: the read's day in the tenant's zone. [reason]: a code only (REFUSED, FAILED, PARTIAL).
 * [counts]: over every row, not only those listed. No identifier and no Google message (ruling 1010).
 */
data class MobileDevicesDto(
    val state: MobileDevicesState,
    val grantUrl: String? = null,
    val readOn: LocalDate? = null,
    val reason: String? = null,
    val counts: MobileDeviceCountsDto? = null,
    val devices: List<MobileDeviceDto> = emptyList(),
)

/**
 * [devices]: rows (a device listed under two people counts twice); [devicesSeen]: the devices Google listed on this read, matched
 * or not (review I-1: zero rows with [devicesSeen] above zero is "none of them is your users'", never "Google lists none");
 * [people]: distinct seats; [onLeavers]: devices of suspended or archived seats not wiped; [compromised], [pending], [stale] (a last
 * sync more than 90 days before the read; no last sync is never stale, ruling 1027), [notEncrypted]; [unmatched]: devices whose
 * addresses matched nobody in the directory, counted only. [atLeast]: a PARTIAL read.
 */
data class MobileDeviceCountsDto(
    val devices: Int,
    val devicesSeen: Int,
    val people: Int,
    val onLeavers: Int,
    val compromised: Int,
    val pending: Int,
    val stale: Int,
    val notEncrypted: Int,
    val unmatched: Int,
    val atLeast: Boolean,
)

/** One device as listed. [email]: the seat's address (the directory's, never Google's device list). [reviewId]: the seat's open device review, if any. */
data class MobileDeviceDto(
    val seatId: String,
    val email: String?,
    val accountState: DeviceAccountState,
    val type: DeviceType,
    val model: String?,
    val os: String?,
    val status: DeviceStatus,
    val lastSyncOn: LocalDate?,
    val compromised: DeviceCompromised,
    val encryption: DeviceEncryption,
    val stale: Boolean,
    val onLeaver: Boolean,
    val reviewId: String? = null,
)
