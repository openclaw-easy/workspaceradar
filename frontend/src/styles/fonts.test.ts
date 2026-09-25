/**
 * The fonts are self-hosted so that no visitor's browser contacts Google before they have agreed
 * to anything (see fonts.css). That is easy to undo silently -- one pasted <link> from a font
 * site's "embed" button brings the third-party request straight back, and the page still looks
 * identical. So it is checked, along with the three ways self-hosting can break without anyone
 * noticing: a rule pointing at a file that is not there, a file shipped that nothing uses, and
 * the licence the OFL requires going missing.
 */
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { describe, expect, it } from "vitest";

const FRONTEND = join(__dirname, "..", "..");
const SRC = join(FRONTEND, "src");
const FONTS_DIR = join(FRONTEND, "public", "fonts");
const FONTS_CSS = readFileSync(join(SRC, "styles", "fonts.css"), "utf8");

// Assembled rather than written out, so this file does not match its own search.
const THIRD_PARTY_FONT_HOSTS = ["fonts." + "googleapis.com", "fonts." + "gstatic.com", "use." + "typekit.net", "fonts." + "bunny.net"];

function filesUnder(dir: string, ext: RegExp): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    if (name === "node_modules") return [];
    if (statSync(path).isDirectory()) return filesUnder(path, ext);
    return ext.test(name) ? [path] : [];
  });
}

function referencedFontFiles(): string[] {
  return [...FONTS_CSS.matchAll(/url\("\/fonts\/([^"]+)"\)/g)].map((m) => m[1]);
}

describe("self-hosted fonts", () => {
  it("nothing loads fonts from a third party -- not the page, not a stylesheet, not code", () => {
    const candidates = [join(FRONTEND, "index.html"), ...filesUnder(SRC, /\.(css|tsx?|html)$/)];
    const offenders = candidates.flatMap((file) => {
      const text = readFileSync(file, "utf8");
      return THIRD_PARTY_FONT_HOSTS.filter((host) => text.includes(host)).map((host) => `${relative(FRONTEND, file)}: ${host}`);
    });

    expect(offenders).toEqual([]);
  });

  it("every file a rule points at exists, and is a real WOFF2", () => {
    const referenced = referencedFontFiles();
    // Guard the guard: a regex that found nothing would make every check below vacuous.
    expect(referenced.length).toBeGreaterThan(5);

    for (const file of referenced) {
      const path = join(FONTS_DIR, file);
      expect(existsSync(path), `${file} is referenced but missing`).toBe(true);
      expect(readFileSync(path).subarray(0, 4).toString("latin1"), `${file} is not WOFF2`).toBe("wOF2");
    }
  });

  it("ships no font file that nothing uses", () => {
    const shipped = readdirSync(FONTS_DIR).filter((f) => f.endsWith(".woff2")).sort();
    expect(shipped).toEqual([...new Set(referencedFontFiles())].sort());
  });

  it("ships the licence the SIL Open Font License requires to travel with the fonts", () => {
    const licence = join(FONTS_DIR, "OFL.txt");
    expect(existsSync(licence)).toBe(true);
    expect(readFileSync(licence, "utf8")).toContain("SIL OPEN FONT LICENSE");
  });

  it("every face keeps text readable while it loads", () => {
    const faces = FONTS_CSS.split("@font-face").slice(1);
    expect(faces.length).toBeGreaterThan(5);
    for (const face of faces) expect(face).toMatch(/font-display:\s*swap/);
  });

  it("declares every family the theme actually uses", () => {
    // Since the MUI migration the font families live in the typed theme, not in stylesheets.
    // A family the theme names but fonts.css never declares would silently fall back to a
    // system font -- or, worse, tempt someone to "fix" it with a Google Fonts link.
    const themeSource = readFileSync(join(SRC, "theme.ts"), "utf8");
    const used = new Set([...themeSource.matchAll(/'"([^"]+)"/g)].map((m) => m[1]).filter((f) => f.startsWith("IBM Plex")));
    const declared = new Set([...FONTS_CSS.matchAll(/font-family:\s*"([^"]+)"/g)].map((m) => m[1]));

    expect(used.size).toBeGreaterThan(0);
    for (const family of used) expect(declared, `${family} is used but never declared`).toContain(family);
  });

  it("preloads only a file that is actually declared", () => {
    const html = readFileSync(join(FRONTEND, "index.html"), "utf8");
    const preloads = [...html.matchAll(/rel="preload"[^>]*href="\/fonts\/([^"]+)"|href="\/fonts\/([^"]+)"[^>]*rel="preload"/gs)]
      .map((m) => m[1] ?? m[2]);

    expect(preloads.length).toBeGreaterThan(0);
    for (const file of preloads) expect(referencedFontFiles()).toContain(file);
  });
});
