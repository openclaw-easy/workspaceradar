#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Deploys the checked-out commit to production. Run by .github/workflows/deploy.yml, with AWS
# credentials from OIDC. Also works by hand with AWS_PROFILE set.
#
# Only the image changes here (and database deletion protection is kept on): every other stack
# parameter keeps its current value, and the
# template itself is applied as committed. The first deploy is deploy.sh's job, because it
# needs the domain, the certificate and the alarm address that this never asks for.
set -euo pipefail

REGION="eu-west-1"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
AWS=(aws --region "$REGION")
# shellcheck source=lib.sh
source "$HERE/lib.sh"

require_bootstrap
stack_exists "$APP_STACK" || {
  echo "Stack $APP_STACK does not exist yet -- the first deploy is by hand, with deploy.sh" >&2
  exit 1
}

REPO_URI="$(stack_output "$BOOTSTRAP_STACK" ImageRepositoryUri)"
EXECUTION_ROLE="$(stack_output "$BOOTSTRAP_STACK" CloudFormationExecutionRoleArn)"
TAG="$(commit_tag)"
push_image "$REPO_URI" "$TAG"

wait_until_stack_idle "$APP_STACK"
PREVIOUS_IMAGE="$(app_parameter ImageUri)"

echo "==> Updating stack $APP_STACK to $REPO_URI:$TAG"
# Parameters not named here keep their previous values (the CLI's deploy does that for an
# existing stack). DatabaseDeletionProtection=true re-asserts what deploy.sh sets after a first
# create, in case that run stopped before it could. --role-arn: CloudFormation acts as the
# execution role, never as this caller.
"${AWS[@]}" cloudformation deploy \
  --stack-name "$APP_STACK" \
  --template-file "$HERE/template.yaml" \
  --role-arn "$EXECUTION_ROLE" \
  --capabilities CAPABILITY_IAM \
  --tags "$STACK_TAGS" \
  --no-fail-on-empty-changeset \
  --parameter-overrides ImageUri="$REPO_URI:$TAG" DatabaseDeletionProtection=true

wait_for_service
# Not rolled back automatically: the stack update itself succeeded, and a smoke test can also
# fail on DNS or the certificate, which a redeploy would not fix. The operator decides.
smoke_test "$(app_parameter DomainName)" || {
  echo "The stack now runs $REPO_URI:$TAG, and the site did not answer." >&2
  echo "Before this deploy it ran $PREVIOUS_IMAGE." >&2
  echo "To roll back: Actions -> Deploy -> Run workflow -> choose the previous release tag." >&2
  exit 1
}
echo "Deployed $REPO_URI:$TAG"
