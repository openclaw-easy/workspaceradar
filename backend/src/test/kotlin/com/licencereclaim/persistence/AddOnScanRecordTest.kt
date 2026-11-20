package com.licencereclaim.persistence

import com.licencereclaim.google.AddOnProducts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AddOnScanRecordTest {
    @Test
    fun `a fetched read lists every product but the unread and the not readable ones`() {
        val r = AddOnScanRecord(fetched = true, unreadProducts = setOf("101038"), notReadableProducts = setOf("101005"), unmatchedAssignments = 0, unavailableReason = null)
        assertThat(r.readProducts).contains("101054", AddOnProducts.VAULT).doesNotContain("101038", "101005")
        assertThat(r.readProducts).hasSize(AddOnProducts.IDS.size - 2)
    }

    @Test
    fun `a read that did not run lists none`() {
        assertThat(AddOnScanRecord(false, emptySet(), emptySet(), 0, "ADDON_STAGE_ERROR").readProducts).isEmpty()
    }
}
