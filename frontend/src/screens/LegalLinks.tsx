import { Box, Link, Typography } from "@mui/material";
import { NOT_AFFILIATED_NOTE } from "../lib/copy";
import { DIRECTORY_BADGES, MARKETPLACE_LISTING } from "../lib/landing";

/**
 * The privacy policy, terms, support page, DPA and Impressum, served by the backend (LegalController) from
 * docs/legal/. Google's OAuth verification checks that the homepage links the privacy policy,
 * and the Marketplace listing points at all three. index.html carries the same links for
 * visitors without JavaScript; src/landing.test.tsx keeps the two identical.
 */
const LEGAL_LINKS = [
  { href: "/privacy", label: "Privacy policy" },
  { href: "/terms", label: "Terms of service" },
  { href: "/support", label: "Support" },
  // The DPA (Art. 28 GDPR) a customer's admin may need to file; every server-rendered page links it too.
  { href: "/dpa", label: "Data processing agreement" },
  // German law (§ 5 DDG) wants the Impressum reachable from every page under a name people
  // recognise; "Impressum" is that name, so it is not translated.
  { href: "/impressum", label: "Impressum" },
  // The contact form (backend, /contact): § 5 DDG's second contact channel besides email.
  { href: "/contact", label: "Contact" },
] as const;

/**
 * [badges] adds the Marketplace listing link and the directory badges, which are for visitors deciding whether to trust the product:
 * only the landing page (Connect) shows them. A signed-in admin has already decided, and links off
 * the site have no place under a screen where they approve changes; so they are off by default.
 */
function LegalLinks({ badges = false }: { badges?: boolean }) {
  return (
    <Box sx={{ py: 3 }}>
      <Box component="nav" aria-label="Legal" sx={{ display: "flex", flexWrap: "wrap", gap: 2.5 }}>
        {LEGAL_LINKS.map(({ href, label }) => (
          <Link key={href} href={href} variant="body2" color="text.secondary" underline="hover">
            {label}
          </Link>
        ))}
      </Box>
      <Typography variant="caption" component="p" sx={{ color: "text.secondary", mt: 1.5 }}>
        {NOT_AFFILIATED_NOTE}
      </Typography>
      {badges && (
        <Box className="marketplace-listing" sx={{ mt: 3 }}>
          <Link href={MARKETPLACE_LISTING.href} target="_blank" rel="noopener" variant="body2" underline="hover">
            {MARKETPLACE_LISTING.label}
          </Link>
        </Box>
      )}
      {badges && (
        <Box className="directory-badges" sx={{ mt: 3, opacity: 0.7, display: "flex", gap: 1.5 }}>
          {DIRECTORY_BADGES.map(({ href, src, alt, width, height }) => (
            <a key={href} href={href} target="_blank" rel="noopener">
              <img src={src} alt={alt} width={width} height={height} loading="lazy" style={{ display: "block" }} />
            </a>
          ))}
        </Box>
      )}
    </Box>
  );
}

export default LegalLinks;
