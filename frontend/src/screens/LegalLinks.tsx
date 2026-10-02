import { Box, Link } from "@mui/material";

/**
 * The privacy policy, terms and support page, served by the backend (LegalController) from
 * docs/legal/. Google's OAuth verification checks that the homepage links the privacy policy,
 * and the Marketplace listing points at all three. index.html carries the same links for
 * visitors without JavaScript; src/landing.test.tsx keeps the two identical.
 */
const LEGAL_LINKS = [
  { href: "/privacy", label: "Privacy policy" },
  { href: "/terms", label: "Terms of service" },
  { href: "/support", label: "Support" },
] as const;

function LegalLinks() {
  return (
    <Box component="nav" aria-label="Legal" sx={{ display: "flex", flexWrap: "wrap", gap: 2.5, py: 3 }}>
      {LEGAL_LINKS.map(({ href, label }) => (
        <Link key={href} href={href} variant="body2" color="text.secondary" underline="hover">
          {label}
        </Link>
      ))}
    </Box>
  );
}

export default LegalLinks;
