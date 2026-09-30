#!/usr/bin/env bash
# Runs release.sh against a stub `aws` (and stub curl/docker) and checks the CloudFormation
# call it makes. No AWS account needed; CI runs it (.github/workflows/ci.yml, "infra" job).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
STUBS="$(mktemp -d)"
LOG="$STUBS/aws.log"
trap 'rm -rf "$STUBS"' EXIT

cat > "$STUBS/aws" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$AWS_LOG"
case "$*" in
  *ImageRepositoryUri*) echo "123456789012.dkr.ecr.eu-west-1.amazonaws.com/licence-reclamation" ;;
  *CloudFormationExecutionRoleArn*) echo "arn:aws:iam::123456789012:role/lr-cicd-cloudformation" ;;
  *ClusterName*) echo "cluster" ;;
  *ServiceName*) echo "service" ;;
  *DomainName*) echo "app.example.test" ;;
esac
exit 0
STUB
printf '#!/bin/sh\necho "{\\"status\\":\\"UP\\"}"\n' > "$STUBS/curl"
printf '#!/bin/sh\necho "docker must not run: the image is already in ECR" >&2\nexit 1\n' > "$STUBS/docker"
chmod +x "$STUBS/aws" "$STUBS/curl" "$STUBS/docker"

AWS_LOG="$LOG" PATH="$STUBS:$PATH" "$HERE/../release.sh" > "$STUBS/out" 2>&1 || { cat "$STUBS/out"; echo "FAIL: release.sh exited non-zero"; exit 1; }

deploy_call="$(grep 'cloudformation deploy' "$LOG")" || { echo "FAIL: no cloudformation deploy call"; exit 1; }
fail=0
check() { # <description> <fixed string the deploy call must contain>
  if [[ "$deploy_call" == *"$2"* ]]; then echo "ok   - $1"; else echo "FAIL - $1 (missing: $2)"; fail=1; fi
}
check "acts as the CloudFormation execution role" "--role-arn arn:aws:iam::123456789012:role/lr-cicd-cloudformation"
# Without --tags the CLI sends an empty tag list, which strips every stack tag (final review).
check "keeps the stack's tags" "--tags project=licence-reclamation"
check "changes only the image parameter" "--parameter-overrides ImageUri=123456789012.dkr.ecr.eu-west-1.amazonaws.com/licence-reclamation:"
exit "$fail"
