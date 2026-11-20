package com.licencereclaim.google

import com.licencereclaim.persistence.AddOnLicenceRecord
import java.util.UUID

/** What an add-on on an idle, suspended or archived seat is to the agent (spec 2026-11-19 §3). */
enum class AddOnTreatment { RELEASABLE, REVIEW, INVENTORY }

data class AddOnProduct(val productId: String, val name: String, val treatment: AddOnTreatment)

/**
 * Every Licensing product read besides the Workspace editions (`Google-Apps`, the roster) and the AI add-ons (`101047`,
 * `101068`, the AI seat view), from Google's product table (developers.google.com/workspace/admin/licensing/v1/how-tos/products,
 * checked 2026-11-19). Education and Cloud Identity Free products are not read: the buyer is a Business domain. No price is
 * seeded for any of them (Rule 3): their prices vary by edition, region and contract.
 */
object AddOnProducts {
    const val ARCHIVED_USER = "101034"
    const val VAULT = "Google-Vault"
    const val VOICE = "101033"
    const val ASSURED_CONTROLS = "101039"
    const val ADDITIONAL_STORAGE = "101043"
    /** Vault kept for a former employee: what it is for, so never a finding. */
    const val VAULT_FORMER_EMPLOYEE_SKU = "Google-Vault-Former-Employee"
    /** Ruling 177: included with most Business editions at no extra cost, so releasing it saves nothing. */
    const val APPSHEET_CORE_SKU = "1010380001"

    /** Spec 2026-11-19 (admin log) §4.1: each Workspace edition's Archived User SKU, from Google's table (checked 2026-11-19). */
    val ARCHIVED_USER_SKU_FOR: Map<String, String> = mapOf(
        "1010020027" to "1010340005",
        "1010020028" to "1010340006",
        "1010020025" to "1010340003",
        "1010020026" to "1010340004",
        "1010020020" to "1010340001",
        "Google-Apps-Unlimited" to "1010340002",
    )

    val ARCHIVED_USER_SKU_NAMES: Map<String, String> = mapOf(
        "1010340005" to "Google Workspace Business Starter - Archived User",
        "1010340006" to "Google Workspace Business Standard - Archived User",
        "1010340003" to "Google Workspace Business Plus - Archived User",
        "1010340004" to "Google Workspace Enterprise Standard - Archived User",
        "1010340001" to "Google Workspace Enterprise Plus - Archived User",
        "1010340002" to "G Suite Business - Archived User",
    )

    val ALL: List<AddOnProduct> = listOf(
        AddOnProduct(ARCHIVED_USER, "Archived User", AddOnTreatment.INVENTORY),
        AddOnProduct(VAULT, "Google Vault", AddOnTreatment.REVIEW),
        AddOnProduct(VOICE, "Google Voice", AddOnTreatment.REVIEW),
        AddOnProduct("101038", "AppSheet", AddOnTreatment.RELEASABLE),
        AddOnProduct("101054", "AppSheet User Pass", AddOnTreatment.RELEASABLE),
        AddOnProduct("101005", "Cloud Identity Premium", AddOnTreatment.RELEASABLE),
        AddOnProduct("101040", "Chrome Enterprise Premium", AddOnTreatment.RELEASABLE),
        AddOnProduct("101036", "Google Meet Global Dialing", AddOnTreatment.RELEASABLE),
        AddOnProduct(ASSURED_CONTROLS, "Assured Controls", AddOnTreatment.REVIEW),
        AddOnProduct("101052", "Google Chat Interoperability", AddOnTreatment.RELEASABLE),
        AddOnProduct("101050", "Colab", AddOnTreatment.RELEASABLE),
        AddOnProduct(ADDITIONAL_STORAGE, "Additional Storage", AddOnTreatment.INVENTORY),
    )

    val IDS: List<String> = ALL.map { it.productId }

    private val byId = ALL.associateBy { it.productId }

    fun product(productId: String): AddOnProduct? = byId[productId]

    fun name(productId: String): String = byId[productId]?.name ?: productId

    /** A product this table does not describe is inventory: nothing is proposed about what we do not know. */
    fun treatment(productId: String, skuId: String): AddOnTreatment = when (skuId) {
        VAULT_FORMER_EMPLOYEE_SKU, APPSHEET_CORE_SKU -> AddOnTreatment.INVENTORY
        else -> byId[productId]?.treatment ?: AddOnTreatment.INVENTORY
    }

    /** Ruling 189: the one inventory rule, read by People and Home alike. An Archived User licence on a seat the Directory lists as archived. */
    fun isArchivedInventory(record: AddOnLicenceRecord, archivedIds: Set<UUID>): Boolean =
        record.productId == ARCHIVED_USER && record.seatId in archivedIds

    /** A seat on Vault Former Employee: Vault kept for a former employee, inventory whatever the seat's state. */
    fun isVaultFormerEmployee(record: AddOnLicenceRecord): Boolean = record.skuId == VAULT_FORMER_EMPLOYEE_SKU
}
