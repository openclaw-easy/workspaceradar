/**
 * public/robots.txt is read by the crawlers that render JavaScript as a rule for the page's own
 * requests too. `App` asks `/api/v1/session` before it renders anything on `/`; when that request
 * is blocked, its failure is indistinguishable from an outage and the first render is the "can't
 * reach the service" alert: no heading, none of the landing copy. Bing indexed exactly that
 * (Bing Webmaster Tools, URL Inspection, 2026-11-03). So the session route must stay allowed
 * while the rest of the API stays out, and this test fails if either half is dropped.
 */
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const ROBOTS = readFileSync(join(__dirname, "..", "public", "robots.txt"), "utf8");

function rules(): { directive: string; path: string }[] {
  return ROBOTS.split("\n")
    .map((line) => line.replace(/#.*/, "").trim())
    .filter((line) => /^(allow|disallow):/i.test(line))
    .map((line) => {
      const [directive, ...rest] = line.split(":");
      return { directive: directive.trim().toLowerCase(), path: rest.join(":").trim() };
    });
}

describe("robots.txt", () => {
  it("lets a rendering crawler ask for the session, so `/` renders Connect and not the outage alert", () => {
    expect(rules()).toContainEqual({ directive: "allow", path: "/api/v1/session" });
  });

  it("still keeps the rest of the API, OAuth and the agent routes out", () => {
    const disallowed = rules()
      .filter((r) => r.directive === "disallow")
      .map((r) => r.path);
    expect(disallowed).toEqual(expect.arrayContaining(["/api/", "/oauth2/", "/agent/"]));
  });

  it("names the sitemap", () => {
    expect(ROBOTS).toContain("Sitemap: https://workspaceradar.com/sitemap.xml");
  });
});
