package com.licencereclaim.api.dto

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/session` -- the current admin, tenant and plan. [adminEmail] is null only in
 *  the narrow window between tenant provisioning and the credential row landing; every
 *  authenticated session otherwise has one. */
data class SessionDto(
    val tenantId: UUID,
    val adminEmail: String?,
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    /** Whether the agent (Home, Activity, briefings) is switched on for this deployment. */
    val agentEnabled: Boolean,
    val suspensionsEnabled: Boolean,
    /** Settings audit spec §4.2: whether Security offers the settings, org-unit and admin-role reads to this tenant. */
    val securityReadsEnabled: Boolean,
    /** Drive sharing spec §7.2: whether the Drive log's section, part, chip and kind exist for this tenant. */
    val driveSharingEnabled: Boolean = false,
    /** Token log spec §5: whether Security shows "App requests and recent access changes" for this tenant. */
    val tokenLogEnabled: Boolean = false,
    /**
     * Alert center spec §5: true when Security's "Google's alerts", its grant, the briefing part and Home's line exist for this tenant;
     * absent otherwise, so the flag off adds no key to the session (review M-5).
     */
    @get:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    val alertCenterEnabled: Boolean? = null,
    /** Mobile devices spec §6: whether Security shows "Phones and tablets", and People its count, for this tenant. */
    val mobileDevicesEnabled: Boolean = false,
    /** Groups audit spec §5: whether Security shows "Groups" (and its grant) and the groups kinds exist for this tenant. */
    val groupsAuditEnabled: Boolean = false,
    /** The agent's persona name; null while it is switched off. */
    val agentName: String?,
)
