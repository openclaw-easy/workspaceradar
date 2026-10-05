import { describe, expect, it } from "vitest";
import { licenceName, shortLicenceName } from "./licence";

describe("licenceName", () => {
  it("uses Google's name without the Google Workspace prefix", () => {
    expect(licenceName("1010020028", { "1010020028": "Google Workspace Business Standard" })).toBe("Business Standard");
  });

  it("keeps names that have no prefix", () => {
    expect(licenceName("1010470001", { "1010470001": "Gemini Business" })).toBe("Gemini Business");
  });

  it("falls back to the SKU id when no name is known", () => {
    expect(licenceName("1010020028", {})).toBe("1010020028");
    expect(licenceName("1010020028")).toBe("1010020028");
    expect(licenceName("1010020028", { "1010020028": "  " })).toBe("1010020028");
  });

  it("never reduces a name to nothing", () => {
    expect(shortLicenceName("Google Workspace")).toBe("Google Workspace");
    expect(shortLicenceName(null)).toBeNull();
  });
});
