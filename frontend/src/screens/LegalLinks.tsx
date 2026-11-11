import { Box, Link, Typography } from "@mui/material";
import { NOT_AFFILIATED_NOTE } from "../lib/copy";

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
 * The legal links and the not-affiliated note. The landing page (Connect) shows the Marketplace listing
 * and the directory badges as well, in its own hero and footer: they are for visitors deciding whether
 * to trust the product, and have no place under a screen where an admin approves changes.
 */
function LegalLinks() {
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
    </Box>
  );
}

export default LegalLinks;
