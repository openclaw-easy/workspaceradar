package com.licencereclaim

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

/**
 * [EnableScheduling] backs both `@Scheduled` sweeps in the application:
 * [com.licencereclaim.scan.RetentionScheduler] (spec section 13's 30-day `scan_evidence`
 * retention -- Rule 9's evidence trail must not become an unbounded EU-hosted store of every
 * employee's email, org unit and login times) and
 * [com.licencereclaim.scan.StaleJobReaper] (a JVM restart or a hung call must not strand a job
 * at QUEUED/ROSTER_READY forever while the UI polls a status nothing will ever advance).
 */
@SpringBootApplication
@EnableScheduling
class LicenceReclaimApplication

fun main(args: Array<String>) {
    runApplication<LicenceReclaimApplication>(*args)
}
