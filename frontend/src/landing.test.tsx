/**
 * index.html carries a static, crawlable copy of the Connect screen (see the comment inside its
 * #root). That is a second copy of product copy, and this project has twice shipped the same
 * rule worded two ways on two screens -- so the copy is not trusted to stay in sync, it is
 * checked.
 *
 * The comparison is on text, block by block and in order, not on markup: the static copy may
 * use different attributes (`class` vs `className`), but every heading, paragraph and list item
 * a crawler reads must be word-for-word what a signed-out visitor sees once React renders.
 */
import { render } from "./test/render";
import { existsSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { describe, expect, it } from "vitest";
import Connect from "./screens/Connect";
import { NOT_AFFILIATED_NOTE, PRODUCT_NAME } from "./lib/copy";
import { DIRECTORY_BADGES, FAQ, FINDINGS, GUIDE_LINKS, MARKETPLACE_BADGE_NOTE, MARKETPLACE_LISTING, REVIEW_LISTINGS, SOURCE_CODE } from "./lib/landing";

const INDEX_HTML = readFileSync(join(__dirname, "..", "index.html"), "utf8");

function parsed(): Document {
  return new DOMParser().parseFromString(INDEX_HTML, "text/html");
}

/** Every heading, paragraph and list item under [root], whitespace-normalised, in order. */
function textBlocks(root: ParentNode): string[] {
  return [...root.querySelectorAll("h1, h2, h3, p, li")].map((el) =>
    (el.textContent ?? "").replace(/\s+/g, " ").trim(),
  );
}

function staticLanding(): Element {
  const landing = parsed().querySelector("#root .static-landing");
  if (!landing) throw new Error("index.html has no .static-landing inside #root");
  return landing;
}

type LdNode = { "@type": string; [key: string]: unknown } & Record<string, any>; // eslint-disable-line @typescript-eslint/no-explicit-any

/** The structured data is an @graph: the app, and the FAQ the page shows. */
function graph(ld: { "@graph"?: LdNode[] }): LdNode[] {
  return ld["@graph"] ?? [];
}
function appNode(ld: { "@graph"?: LdNode[] }): LdNode {
  const app = graph(ld).find((n) => n["@type"] === "SoftwareApplication");
  if (!app) throw new Error("no SoftwareApplication in the JSON-LD graph");
  return app;
}

describe("the static landing copy in index.html", () => {
  it("says what Google requires before anyone pays for approved actions", () => {
    const changes = FINDINGS.find((f) => f.title === "Changes you approve");
    expect(changes?.text).toContain("Automatic licensing has to be off first.");
    const answer = FAQ.find((f) => f.q === "What if automatic licensing is on?")?.a;
    expect(answer).toContain("Cloud Identity");
    expect(answer).toContain("Google Cloud's agreement");
  });

  it("says exactly what the Connect screen says, block for block", () => {
    const { container } = render(<Connect />);

    const fromReact = textBlocks(container);
    const fromHtml = textBlocks(staticLanding());

    // Guard the guard: an empty list on both sides would compare equal and prove nothing.
    expect(fromReact.length).toBeGreaterThan(4);
    expect(fromHtml).toEqual(fromReact);
  });

  it("works without JavaScript: the action is a real link to the OAuth route Connect uses", () => {
    const { container } = render(<Connect />);
    const reactHref = container.querySelector("a.connect__action")?.getAttribute("href");
    const htmlHref = staticLanding().querySelector("a.connect__action")?.getAttribute("href");

    expect(reactHref).toBe("/oauth2/authorize");
    expect(htmlHref).toBe(reactHref);
  });

  it("links the legal pages exactly as the Connect screen does (Google checks the homepage for them)", () => {
    const { container } = render(<Connect />);
    const links = (root: ParentNode) =>
      [...root.querySelectorAll('nav[aria-label="Legal"] a')].map((a) => [a.getAttribute("href"), a.textContent?.trim()]);

    expect(links(container)).toEqual([
      ["/privacy", "Privacy policy"],
      ["/terms", "Terms of service"],
      ["/support", "Support"],
      ["/dpa", "Data processing agreement"],
      ["/impressum", "Impressum"],
      ["/contact", "Contact"],
    ]);
    expect(links(staticLanding())).toEqual(links(container));
  });

  it("carries the directory badges exactly as the Connect screen does (the directory's verifier reads the static page)", () => {
    const { container } = render(<Connect />);
    const badges = (root: ParentNode) =>
      [...root.querySelectorAll(".directory-badges a")].map((a) => [
        a.getAttribute("href"),
        a.getAttribute("rel"),
        a.querySelector("img")?.getAttribute("src"),
        a.querySelector("img")?.getAttribute("alt"),
      ]);

    expect(badges(container)).toEqual(
      DIRECTORY_BADGES.map(({ href, src, alt }) => [href, "noopener", src, alt]),
    );
    expect(badges(staticLanding())).toEqual(badges(container));
    // Self-hosted, so the CSP's img-src 'self' holds; the file must exist where the page says.
    for (const { src } of DIRECTORY_BADGES) {
      expect(existsSync(resolve(__dirname, "..", "public", src.replace(/^\//, "")))).toBe(true);
    }
  });

  it("shows Google's Marketplace badge first, undimmed, with Google's trademark line, on both copies", () => {
    const { container } = render(<Connect />);
    for (const root of [container, staticLanding()]) {
      const first = root.querySelector(".directory-badges a");
      expect(first?.getAttribute("href")).toBe(MARKETPLACE_LISTING.href);
      expect(first?.querySelector("img")?.getAttribute("src")).toBe("/badges/google-workspace-marketplace-badge.svg");
      expect(root.querySelector(".badge-note")?.textContent?.trim()).toBe(MARKETPLACE_BADGE_NOTE);
    }
    expect(DIRECTORY_BADGES[0].dimmed).toBe(false);
    const google = container.querySelector<HTMLImageElement>(".directory-badges a img");
    expect(google?.style.opacity).toBe("1");
  });

  it("links the Marketplace listing exactly as the Connect screen does, and lists it in sameAs", () => {
    const { container } = render(<Connect />);
    const listing = (root: ParentNode) =>
      [...root.querySelectorAll(".marketplace-listing a")].map((a) => [
        a.getAttribute("href"),
        a.getAttribute("target"),
        a.getAttribute("rel"),
        a.textContent?.trim(),
      ]);

    expect(listing(container)).toEqual([[MARKETPLACE_LISTING.href, "_blank", "noopener", MARKETPLACE_LISTING.label]]);
    expect(listing(staticLanding())).toEqual(listing(container));
    expect(INDEX_HTML).toContain(`"${MARKETPLACE_LISTING.href}"`);
  });

  it("puts the GitHub badge in the top bar's corner, exactly as the Connect screen does, and lists the repository in sameAs", () => {
    const { container } = render(<Connect />);
    const source = (root: ParentNode) =>
      [...root.querySelectorAll("a.github-badge")].map((a) => [
        a.getAttribute("href"),
        a.getAttribute("target"),
        a.getAttribute("rel"),
        a.getAttribute("title"),
        a.textContent?.trim(),
        a.querySelector("svg") !== null,
      ]);

    expect(source(container)).toEqual([[SOURCE_CODE.href, "_blank", "noopener", SOURCE_CODE.title, SOURCE_CODE.label, true]]);
    expect(source(staticLanding())).toEqual(source(container));
    expect(SOURCE_CODE.href).toBe("https://github.com/openclaw-easy/workspaceradar");
    expect(INDEX_HTML).toContain(`"${SOURCE_CODE.href}"`);
  });

  it("shows the profiles as badges exactly as the Connect screen does, each with its mark, and lists each in sameAs", () => {
    const { container } = render(<Connect />);
    const links = (root: ParentNode) =>
      [...root.querySelectorAll(".review-listings a")].map((a) => [
        a.getAttribute("href"),
        a.getAttribute("rel"),
        a.getAttribute("aria-label"),
        a.textContent?.trim(),
        a.querySelector("path")?.getAttribute("d"),
        a.querySelector("img"),
      ]);

    expect(links(container)).toEqual(REVIEW_LISTINGS.map(({ href, label, name, icon }) => [href, "noopener", label, name, icon, null]));
    expect(links(staticLanding())).toEqual(links(container));
    for (const { href } of REVIEW_LISTINGS) expect(INDEX_HTML).toContain(`"${href}"`);
  });

  it("links the guides exactly as the Connect screen does, so crawlers reach them from the home page", () => {
    const { container } = render(<Connect />);
    const links = (root: ParentNode) =>
      [...root.querySelectorAll('nav[aria-label="Guides"] a')].map((a) => [a.getAttribute("href"), a.textContent?.trim()]);

    expect(links(container)).toEqual(GUIDE_LINKS.map(({ href, label }) => [href, label]));
    expect(links(staticLanding())).toEqual(links(container));
  });

  it("names the product WorkspaceRadar in the title, the structured data and the page itself", () => {
    const { container } = render(<Connect />);
    const doc = parsed();
    const jsonLd = appNode(JSON.parse(doc.querySelector('script[type="application/ld+json"]')?.textContent ?? "{}"));

    expect(doc.title).toContain(PRODUCT_NAME);
    expect(jsonLd.name).toBe(PRODUCT_NAME);
    expect(container.textContent).toContain(PRODUCT_NAME);
    expect(PRODUCT_NAME).toBe("WorkspaceRadar");
  });

  it("says, on the page and in the static copy, that the product is not Google's", () => {
    const { container } = render(<Connect />);

    expect(container.textContent).toContain(NOT_AFFILIATED_NOTE);
    expect(staticLanding().textContent?.replace(/\s+/g, " ")).toContain(NOT_AFFILIATED_NOTE);
  });

  it("captures nothing -- no form, no input (zero-friction onboarding, CLAUDE.md rule 4)", () => {
    expect(staticLanding().querySelector("form, input, textarea, select")).toBeNull();
  });

  it("is hidden before first paint only for a signed-in browser, which the server's marker cookie names", () => {
    const doc = parsed();
    const headScripts = [...doc.head.querySelectorAll("script:not([type])")].map((s) => s.textContent ?? "");
    const headStyles = [...doc.head.querySelectorAll("style")].map((s) => s.textContent ?? "");

    // A signed-out visitor paints this copy at once (React then renders the same text); a signed-in
    // admin, marked by `wr_app=1` (SecurityHeadersFilter), never sees it flash before the dashboard.
    const gate = headScripts.find((t) => t.includes('classList.add("app")'));
    expect(gate).toBeDefined();
    expect(gate).toContain("wr_app=1");
    expect(gate).toContain("document.cookie");
    expect(headScripts.some((t) => t.includes('classList.add("js")'))).toBe(false);
    expect(headStyles.some((t) => /\.app\s+\.static-landing\s*\{\s*display:\s*none/.test(t))).toBe(true);
  });
});

describe("the page's machine-readable description", () => {
  it("has a real description and a title that says what the product does", () => {
    const doc = parsed();
    // US spelling in the title: searchers type "license", even in the UK (docs/SEO-KEYWORDS.md).
    // The page itself keeps the house spelling, "licence".
    expect(doc.title).toMatch(/Google Workspace licenses/i);
    const description = doc.querySelector('meta[name="description"]')?.getAttribute("content") ?? "";
    // The differentiator has to be in the one sentence a search result shows.
    expect(description).toMatch(/Reports API/);
    expect(description).toMatch(/not last sign-in|rather than last sign-in/i);
    // Google shows about 155 characters; a longer one is cut mid-sentence (it was 294 until 2026-10-13).
    expect(description.length).toBeLessThanOrEqual(160);
  });

  it("ships JSON-LD that parses, names only the real domain and files, and invents no price or rating", () => {
    const raw = parsed().querySelector('script[type="application/ld+json"]')?.textContent;
    expect(raw).toBeTruthy();
    const ld = appNode(JSON.parse(raw!));

    expect(ld["@type"]).toBe("SoftwareApplication");
    // The domain and the images exist since 2026-10-05, so they may be named -- and every image
    // named must be a file this site actually serves (frontend/public).
    expect(ld.url).toBe("https://workspaceradar.com/");
    // The organisation is one node with an id, which the app, the site and every guide point at
    // (backend Guide.ORGANIZATION_ID), so an engine merges them into one entity.
    const org = graph(JSON.parse(raw!)).find((n) => n["@type"] === "Organization")!;
    expect(org["@id"]).toBe("https://workspaceradar.com/#organization");
    expect(ld.publisher["@id"]).toBe(org["@id"]);
    expect(org.logo.url).toBe("https://workspaceradar.com/icon-512.png");
    // The brand is two dictionary words, which engines split; the alternate spelling is the one they try.
    expect(org.alternateName).toBe("Workspace Radar");
    expect(org.email).toBe("contact@workspaceradar.com");
    expect(org.address.addressLocality).toBe("Erlangen");
    for (const url of [ld.image, org.logo.url]) {
      expect(existsSync(resolve(__dirname, "../public", new URL(url).pathname.slice(1)))).toBe(true);
    }
    // Still none of these: a fabricated one would be a false claim served to every crawler and
    // every AI answer engine that reads this page -- the Rule 9 problem, in metadata. A SearchAction
    // would name a search that doesn't exist.
    expect(ld).not.toHaveProperty("offers");
    expect(ld).not.toHaveProperty("aggregateRating");
    // sameAs lists only profiles that exist and name WorkspaceRadar (the guides' graph, Guide.kt
    // SAME_AS, carries the same list). AlternativeTo joins once its page is public.
    expect(org.sameAs).toEqual([
      "https://findly.tools/workspaceradar",
      "https://doi.org/10.5281/zenodo.23625450",
      "https://www.wikidata.org/wiki/Q141841196",
      "https://www.saashub.com/workspaceradar",
      "https://workspace.google.com/marketplace/app/workspaceradar/914438602226",
      "https://www.crunchbase.com/organization/workspaceradar",
      "https://www.linkedin.com/company/workspaceradar/",
      "https://www.g2.com/products/workspaceradar/reviews",
      "https://www.capterra.com/p/10285715/WorkspaceRadar/",
      "https://www.producthunt.com/products/workspaceradar",
      "https://github.com/openclaw-easy/workspaceradar",
    ]);
    const site = graph(JSON.parse(raw!)).find((n) => n["@type"] === "WebSite")!;
    expect(site["@id"]).toBe("https://workspaceradar.com/#website");
    expect(site).not.toHaveProperty("potentialAction");
    const page = graph(JSON.parse(raw!)).find((n) => n["@type"] === "WebPage")!;
    expect(page.speakable.cssSelector).toEqual(["main.static-landing > h1", "main.static-landing > h1 + p"]);
    expect(ld.isAccessibleForFree).toBe(true);
  });

  it("opens with a definition sentence that says what the product is, and names the old product name once", () => {
    const firstParagraph = staticLanding().querySelector("h1 + p")?.textContent?.replace(/\s+/g, " ").trim() ?? "";
    expect(firstParagraph).toMatch(/^WorkspaceRadar is an AI agent that finds the Google Workspace \(formerly G Suite\) licences/);
    expect(staticLanding().textContent).toContain("looks at licences, not at people");
  });

  it("makes the same promise in both copies: it proposes, and changes nothing without approval of that specific change", () => {
    const promise =
      "On the paid plan it rescans every week, briefs you by email and proposes what to do. It changes nothing without your approval of that specific change, and every change is logged.";
    const { container } = render(<Connect />);
    expect(container.textContent?.replace(/\s+/g, " ")).toContain(promise);
    expect(staticLanding().textContent?.replace(/\s+/g, " ")).toContain(promise);
  });

  it("ships FAQ structured data word-for-word what the page shows, and features that match the page", () => {
    const ld = JSON.parse(parsed().querySelector('script[type="application/ld+json"]')!.textContent!);
    const faqNode = graph(ld).find((n) => n["@type"] === "FAQPage");
    // Google only accepts FAQ markup for questions visible on the page: same questions, same answers.
    expect(faqNode?.mainEntity.map((q: LdNode) => [q.name, q.acceptedAnswer.text])).toEqual(FAQ.map((f) => [f.q, f.a]));
    const { container } = render(<Connect />);
    for (const f of FAQ) {
      expect(container.textContent).toContain(f.q);
      expect(container.textContent).toContain(f.a);
    }
    expect(appNode(ld).featureList).toEqual(FINDINGS.map((f) => `${f.title}: ${f.text}`));
  });

  it("links the favicon set, manifest and share image, all served from public/", () => {
    const doc = parsed();
    const hrefs = [...doc.querySelectorAll('link[rel="icon"], link[rel="apple-touch-icon"], link[rel="manifest"]')].map((l) => l.getAttribute("href")!);
    expect(hrefs).toEqual(expect.arrayContaining(["/favicon.ico", "/favicon.svg", "/apple-touch-icon.png", "/site.webmanifest"]));
    const og = doc.querySelector('meta[property="og:image"]')?.getAttribute("content");
    expect(og).toBe("https://workspaceradar.com/og-image.jpg");
    for (const path of [...hrefs, new URL(og!).pathname]) {
      expect(existsSync(resolve(__dirname, "../public", path.slice(1)))).toBe(true);
    }
  });
});
