package com.licencereclaim.scan

import java.util.UUID

/**
 * Told that a tenant's currency, plan, renewal date or a price has changed and its stored figures have been repriced,
 * inside that transaction and under the tenant lock. A throw rolls the change back, so a figure and what repeats it
 * cannot part.
 */
fun interface FiguresChangedListener {
    fun figuresChanged(tenantId: UUID)
}
