package com.licencereclaim.persistence

import com.licencereclaim.auth.GrantFeature
import com.licencereclaim.auth.ReadDenied
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Rulings 933 and 1041: whether the tenant's latest finished scan was refused by Google for the read [GrantFeature] asks for, each
 * answered by that read's own table. Any other feature: false (its grant follows its own rule).
 */
@Component
class LatestReadDenials(
    private val alerts: AlertCenterRepository,
    private val devices: MobileDeviceRepository,
    private val groups: GroupsAuditRepository,
) : ReadDenied {
    override fun latestReadDenied(tenantId: UUID, feature: GrantFeature): Boolean = when (feature) {
        GrantFeature.ALERT_CENTER -> alerts.latestReadDenied(tenantId)
        GrantFeature.DEVICES_READ -> devices.latestReadDenied(tenantId)
        GrantFeature.GROUPS_READ -> groups.latestReadDenied(tenantId)
        GrantFeature.DIRECTORY_WRITE, GrantFeature.SECURITY_READ, GrantFeature.DATA_TRANSFER -> false
    }
}
