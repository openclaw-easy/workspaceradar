/**
 * What a write says when `CurrentAdminGuard` refused it: another admin has connected the domain
 * since this session began (409 `SIGN_IN_AGAIN`, ruling 37). Trying again can never work, so it
 * says why and links to signing in, and what finishing that link does: the signer becomes the
 * connected admin again (ruling 77). Every screen that writes uses this one sentence and link.
 */
import { Alert, type AlertProps, Button } from "@mui/material";
import { SIGN_IN_AGAIN_HREF, SIGN_IN_AGAIN_LABEL, SIGN_IN_AGAIN_TEXT } from "../lib/agent";

export function SignInAgainLink() {
  return (
    <Button color="inherit" size="small" href={SIGN_IN_AGAIN_HREF} sx={{ whiteSpace: "nowrap" }}>
      {SIGN_IN_AGAIN_LABEL}
    </Button>
  );
}

export function SignInAgainAlert({ sx }: { sx?: AlertProps["sx"] }) {
  return (
    <Alert severity="warning" variant="outlined" role="alert" sx={sx} action={<SignInAgainLink />}>
      {SIGN_IN_AGAIN_TEXT}
    </Alert>
  );
}
