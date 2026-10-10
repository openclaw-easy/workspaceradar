package com.licencereclaim.billing

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/**
 * Stripe's webhook (spec §4.5). The event is read as plain JSON for its id, type and the id it
 * names, never as an SDK object: the subscription itself is re-fetched, so the event's API version
 * and snapshot do not matter.
 *
 * Recording the event id and storing the fetched subscription share one transaction. If the fetch
 * or the store fails, the id is rolled back with it, so Stripe's retry is processed rather than
 * dismissed as a duplicate.
 */
@Component
class StripeWebhookHandler(
    private val props: BillingProperties,
    private val accounts: BillingAccountRepository,
    private val billing: BillingService,
    private val objectMapper: ObjectMapper,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(StripeWebhookHandler::class.java)

    enum class Outcome { PROCESSED, DUPLICATE, IGNORED, BAD_SIGNATURE, MALFORMED }

    fun handle(payload: String, signature: String?, now: Instant = Instant.now()): Outcome {
        if (!StripeSignature.isValid(payload, signature, props.stripeWebhookSecret)) return Outcome.BAD_SIGNATURE
        val event = runCatching { objectMapper.readTree(payload) }.getOrNull()
        val id = event?.path("id")?.textOrNull()
        val type = event?.path("type")?.textOrNull()
        if (id == null || type == null) {
            // Signed by Stripe yet unusable: a Stripe change worth knowing about. The type only, never the body.
            log.warn("signed Stripe webhook is not a usable event (type {}); answered 400", type ?: "unreadable")
            return Outcome.MALFORMED
        }
        val obj = event.path("data").path("object")
        return tx.execute {
            if (!accounts.recordEvent(id, type, now)) return@execute Outcome.DUPLICATE
            val subscriptionId = when (type) {
                CHECKOUT_COMPLETED -> obj.path("subscription").textOrNull()
                in SUBSCRIPTION_EVENTS -> obj.path("id").textOrNull()
                else -> null
            } ?: return@execute Outcome.IGNORED
            billing.syncSubscription(subscriptionId, obj.path("client_reference_id").textOrNull())
            Outcome.PROCESSED
        }!!
    }

    private fun JsonNode.textOrNull(): String? = if (isTextual && asText().isNotEmpty()) asText() else null

    companion object {
        const val CHECKOUT_COMPLETED = "checkout.session.completed"
        val SUBSCRIPTION_EVENTS = setOf(
            "customer.subscription.created", "customer.subscription.updated", "customer.subscription.deleted",
        )
    }
}

/**
 * `POST /stripe/webhook`: outside `/api`, no session. The signature is the authority, as the HMAC
 * token is for unsubscribe; SameOriginWriteFilter lets it through because Stripe sends neither
 * `Sec-Fetch-Site` nor `Origin`. 404 while no webhook secret is configured.
 */
@RestController
class StripeWebhookController(private val props: BillingProperties, private val handler: StripeWebhookHandler) {

    private val log = LoggerFactory.getLogger(StripeWebhookController::class.java)

    @PostMapping("/stripe/webhook")
    fun receive(
        @RequestBody(required = false) body: ByteArray?,
        @RequestHeader("Stripe-Signature", required = false) signature: String?,
    ): ResponseEntity<Void> {
        if (!props.webhookConfigured) return ResponseEntity.notFound().build()
        val outcome = try {
            handler.handle(String(body ?: ByteArray(0), Charsets.UTF_8), signature)
        } catch (e: Exception) {
            // The cause's class and message (Stripe's and the database's carry no body or secret),
            // never the body itself: Stripe retries for three days.
            val cause = e.cause ?: e
            log.error("Stripe webhook failed; Stripe will retry: {}: {}", cause.javaClass.name, cause.message)
            return ResponseEntity.internalServerError().build()
        }
        return when (outcome) {
            StripeWebhookHandler.Outcome.BAD_SIGNATURE -> {
                log.warn("Stripe webhook refused: missing or invalid signature")
                ResponseEntity.badRequest().build()
            }
            StripeWebhookHandler.Outcome.MALFORMED -> ResponseEntity.badRequest().build()
            else -> ResponseEntity.ok().build()
        }
    }
}
