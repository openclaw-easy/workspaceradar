package com.licencereclaim.scan

import com.licencereclaim.persistence.ScanJob
import java.util.UUID

/** Told once a scan is finished and final. Callers wrap it: it must never fail or change the scan. */
fun interface ScanFinishedListener {
    fun scanFinished(tenantId: UUID, job: ScanJob)

    companion object {
        val NONE = ScanFinishedListener { _, _ -> }
    }
}
