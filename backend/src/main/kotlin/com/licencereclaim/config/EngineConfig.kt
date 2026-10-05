package com.licencereclaim.config

import com.licencereclaim.ai.AiSeatEngine
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.SavingsEngine
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The decision engines are deliberately free of Spring annotations: they are pure functions of
 * their inputs, with no I/O and no ambient clock, which is what makes them testable without a
 * container. Wiring them here keeps that property while still letting stages take them as
 * constructor dependencies. Do not move these annotations onto the engines themselves.
 */
@Configuration
class EngineConfig {
    @Bean fun pricingEngine() = PricingEngine()
    @Bean fun dormancyEngine() = DormancyEngine()
    @Bean fun savingsEngine() = SavingsEngine()
    @Bean fun activitySignalMapper() = ActivitySignalMapper()
    @Bean fun aiSeatEngine() = AiSeatEngine()
    @Bean fun changeEngine() = com.licencereclaim.history.ChangeEngine()
    @Bean fun bankedSavingsCalculator(calendar: BusinessCalendar) = com.licencereclaim.history.BankedSavingsCalculator(calendar.zone)
    @Bean fun renewalPlanner(savings: SavingsEngine) = com.licencereclaim.renewal.RenewalPlanner(savings)
    @Bean fun unassignedSeatsCalculator() = com.licencereclaim.savings.UnassignedSeatsCalculator()
    @Bean fun editionFitEngine() = com.licencereclaim.savings.EditionFitEngine()
    @Bean fun sharedMailboxEngine() = com.licencereclaim.savings.SharedMailboxEngine()
    @Bean fun hygieneEngine() = com.licencereclaim.hygiene.HygieneEngine()
}
