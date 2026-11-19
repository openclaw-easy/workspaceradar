package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Spec 2026-11-19 §3: the table of products read, and what each is to an idle seat. */
class AddOnProductsTest {
    @Test
    fun `the twelve products the spec lists, and none it leaves out`() {
        assertThat(AddOnProducts.IDS).containsExactlyInAnyOrder(
            "101034", "Google-Vault", "101033", "101038", "101054", "101005", "101040", "101036", "101039", "101052", "101050", "101043",
        )
        assertThat(AddOnProducts.IDS).doesNotContain("Google-Apps", "101047", "101068")
    }

    @Test
    fun `each product's treatment, and the SKUs that are inventory whatever their product`() {
        assertThat(AddOnProducts.treatment("101034", "1010340002")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("101043", "1010430001")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("Google-Vault", "Google-Vault")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("Google-Vault", "Google-Vault-Former-Employee")).isEqualTo(AddOnTreatment.INVENTORY)
        assertThat(AddOnProducts.treatment("101033", "1010330003")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("101039", "1010390001")).isEqualTo(AddOnTreatment.REVIEW)
        assertThat(AddOnProducts.treatment("101038", "1010380002")).isEqualTo(AddOnTreatment.RELEASABLE)
        assertThat(AddOnProducts.treatment("101038", AddOnProducts.APPSHEET_CORE_SKU)).isEqualTo(AddOnTreatment.INVENTORY)
        listOf("101054", "101005", "101040", "101036", "101052", "101050").forEach {
            assertThat(AddOnProducts.treatment(it, "x")).describedAs(it).isEqualTo(AddOnTreatment.RELEASABLE)
        }
        assertThat(AddOnProducts.treatment("999999", "x")).describedAs("a product the table does not describe").isEqualTo(AddOnTreatment.INVENTORY)
    }
}
