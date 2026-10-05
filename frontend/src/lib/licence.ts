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
