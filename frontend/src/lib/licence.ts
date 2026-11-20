import type { TenantSkuPriceDto } from "../api/types";

/**
 * Licence names for people, not SKU ids. Google's own product name comes from the licensing API
 * (`SeatPageDto.skuNames`, `ReleasedLicenceDto.skuName`); the "Google Workspace " prefix every
 * Workspace edition carries is dropped, because on a screen about Workspace it says nothing.
 * Falls back to the SKU id, never to a guess.
 */
export function licenceName(skuId: string, names?: Record<string, string> | null): string {
  return shortLicenceName(names?.[skuId]) ?? skuId;
}

/** "Google Workspace Business Standard" -> "Business Standard"; null for a missing name. */
export function shortLicenceName(name: string | null | undefined): string | null {
  const trimmed = name?.trim();
  if (!trimmed) return null;
  return trimmed.replace(/^Google Workspace\s+/i, "") || trimmed;
}

/** Spec 2026-11-20 §0.2, verbatim (ruling 274): why a licence the latest scan did not show is still listed. */
export function notSeenText(sku: Pick<TenantSkuPriceDto, "notSeen" | "productName" | "declaredPrice">): string {
  // Only a rate the admin entered can be kept: a row without one says nothing about a rate.
  const kept = sku.declaredPrice ? " Your rate is kept." : "";
  if (sku.notSeen === "PRODUCT_UNREAD") {
    return `Not seen on the latest scan: Google's list of ${sku.productName ?? "these"} licences could not be read.${kept}`;
  }
  return `Not seen on the latest scan.${kept}`;
}
