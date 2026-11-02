/**
 * What the admin reads after answering proposals: one line per answer, newest first, so a second
 * answer never wipes out the first one's result. The newest takes focus, since the card that had
 * it is gone (otherwise focus would fall to the page).
 */
import { Alert, Box, Button, Stack } from "@mui/material";
import { useEffect, useRef } from "react";
import type { Said } from "../lib/actions";

export default function SaidList({ said, sx }: { said: Said[]; sx?: object }) {
  const newest = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (said.length > 0) newest.current?.focus();
  }, [said.length]);
  if (said.length === 0) return null;
  return (
    <Stack spacing={1} sx={sx}>
      {[...said].reverse().map((s, i) => (
        <Alert
          key={s.id}
          ref={i === 0 ? newest : undefined}
          tabIndex={-1}
          severity={s.severity}
          variant="outlined"
          role="status"
          sx={{ outline: "none" }}
          action={
            s.link ? (
              <Button color="inherit" size="small" href={s.link.href}>
                {s.link.label}
              </Button>
            ) : undefined
          }
        >
          {s.about && (
            <Box component="span" sx={{ display: "block", fontWeight: 600, overflowWrap: "anywhere" }}>
              {s.about}
            </Box>
          )}
          {s.text}
        </Alert>
      ))}
    </Stack>
  );
}
