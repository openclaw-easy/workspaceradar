/**
 * The WorkspaceRadar mark: a radar sweeping the domain, the amber blip the idle licence it found.
 * One file (`public/logo.svg`) for the header, Connect, the favicon and the share image, so the
 * brand can't drift between them. Decorative here: the product name always sits beside it.
 */
import { Box } from "@mui/material";

export default function Logo({ size = 32, onColour = false }: { size?: number; onColour?: boolean }) {
  return (
    <Box
      component="img"
      src="/logo.svg"
      alt=""
      aria-hidden
      width={size}
      height={size}
      sx={{
        display: "block",
        flexShrink: 0,
        borderRadius: `${Math.round(size * 0.23)}px`,
        // On the gradient hero the tile would melt into its background; a light ring keeps it a mark.
        ...(onColour && { boxShadow: "0 0 0 2px rgba(255,255,255,0.35), 0 4px 12px rgba(15,23,42,0.25)" }),
      }}
    />
  );
}
