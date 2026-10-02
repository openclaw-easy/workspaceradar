#!/usr/bin/env bash
# Runs release.sh and deploy.sh against stub `aws`, `docker`, `git`, `curl` and `sleep`, one
# scenario at a time, and checks what they do. No AWS account needed; CI runs it
# (.github/workflows/ci.yml, "infra" job).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="123456789012.dkr.ecr.eu-west-1.amazonaws.com/licence-reclamation"
PREVIOUS_IMAGE="$REPO:0123456789ab"
fail=0

# The stub aws. Its behaviour is set per scenario through STUB_* variables; every call is
# appended to $STUB_DIR/aws.log. StackStatus answers are taken one per call from
# $STUB_DIR/statuses (the last line repeats), so a scenario can script a stack that is busy.
write_stubs() {
  cat > "$STUB_DIR/aws" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$STUB_DIR/aws.log"
case "$*" in
  *"describe-stacks --stack-name licence-reclamation-cicd"*)
    if [[ -n "${STUB_DESCRIBE_ERROR:-}" ]]; then echo "$STUB_DESCRIBE_ERROR" >&2; exit 254; fi ;;
  # The bare existence check on the app stack (no --query), as stack_exists makes it.
  *"describe-stacks --stack-name licence-reclamation")
    if [[ -n "${STUB_APP_STACK_MISSING:-}" ]]; then
      echo "An error occurred (ValidationError): Stack with id licence-reclamation does not exist" >&2; exit 254
    fi ;;
esac
case "$*" in
  *StackStatus*)
    status="$(head -n 1 "$STUB_DIR/statuses")"
    [[ "$(wc -l < "$STUB_DIR/statuses")" -gt 1 ]] && sed -i.bak 1d "$STUB_DIR/statuses"
    echo "$status" ;;
  *ImageRepositoryUri*) echo "123456789012.dkr.ecr.eu-west-1.amazonaws.com/licence-reclamation" ;;
  *CloudFormationExecutionRoleArn*) echo "arn:aws:iam::123456789012:role/lr-cicd-cloudformation" ;;
  *ClusterName*) echo "cluster" ;;
  *ServiceName*) echo "service" ;;
  *DomainName*) echo "app.example.test" ;;
  *ParameterKey==\'ImageUri\'*) echo "123456789012.dkr.ecr.eu-west-1.amazonaws.com/licence-reclamation:0123456789ab" ;;
  *"ecr describe-images"*) [[ -z "${STUB_IMAGE_MISSING:-}" ]] || exit 254 ;;
  *"ecr get-login-password"*) echo "password" ;;
  *Certificate.Status*) echo "ISSUED" ;;
  *"secretsmanager describe-secret"*) echo "arn:aws:secretsmanager:eu-west-1:123456789012:secret:licence-reclamation/app" ;;
esac
exit 0
STUB
  cat > "$STUB_DIR/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$STUB_DIR/docker.log"
# Read the password piped in, as the real login does: exiting first could hit the stub aws
# with SIGPIPE, which pipefail turns into a random failure of any scenario that builds.
[[ "$1" != "login" ]] || cat > /dev/null
if [[ "$1" == "build" ]]; then
  count="$(cat "$STUB_DIR/build-count" 2>/dev/null || echo 0)"
  echo $((count + 1)) > "$STUB_DIR/build-count"
  [[ "$count" -ge "${STUB_BUILD_FAILURES:-0}" ]] || { echo "429 Too Many Requests (stub)" >&2; exit 1; }
fi
exit 0
STUB
  cat > "$STUB_DIR/curl" <<'STUB'
#!/usr/bin/env bash
[[ "${STUB_SITE:-up}" == "up" ]] || exit 22
for arg in "$@"; do [[ "$arg" == */actuator/health/liveness ]] && echo '{"status":"UP"}'; done
exit 0
STUB
  # The stub git: a fixed commit, and a working tree that is dirty only when STUB_DIRTY is set,
  # so no scenario depends on the state of the checkout the test runs in.
  cat > "$STUB_DIR/git" <<'STUB'
#!/usr/bin/env bash
case "$*" in
  *rev-parse*) echo "abcdef123456" ;;
  *"status --porcelain"*) [[ -z "${STUB_DIRTY:-}" ]] || echo " M backend/build.gradle.kts" ;;
esac
exit 0
STUB
  printf '#!/bin/sh\nexit 0\n' > "$STUB_DIR/sleep"
  chmod +x "$STUB_DIR"/aws "$STUB_DIR"/docker "$STUB_DIR"/git "$STUB_DIR"/curl "$STUB_DIR"/sleep
}

# run_script <script> <scenario name> [VAR=value ...]: fresh stubs, then the script with those
# settings. STATUSES (newline-separated) scripts the stack's status answers. Leaves the exit
# code in $status, the output in $STUB_DIR/out, and the stack deploy calls in
# $STUB_DIR/deploy_calls.
run_script() {
  local script="$1" name="$2"; shift 2
  STUB_DIR="$(mktemp -d)"
  export STUB_DIR
  printf '%b\n' "${STATUSES:-UPDATE_COMPLETE}" > "$STUB_DIR/statuses"
  write_stubs
  echo "# $name"
  set +e
  # shellcheck disable=SC2086 # $script is "<file> [args]", split on purpose
  env "$@" PATH="$STUB_DIR:$PATH" "$HERE"/../$script > "$STUB_DIR/out" 2>&1
  status=$?
  set -e
  grep 'cloudformation deploy' "$STUB_DIR/aws.log" > "$STUB_DIR/deploy_calls" 2>/dev/null || true
}
run_release() { run_script release.sh "$@"; }
# deploy.sh with its required settings, and an explicit network so it never looks up a VPC.
run_deploy() {
  local name="$1"; shift
  run_script "deploy.sh profile" "$name" DOMAIN_NAME=app.example.test \
    CERTIFICATE_ARN=arn:aws:acm:eu-west-1:123456789012:certificate/x ALARM_EMAIL=ops@example.test \
    VPC_ID=vpc-1 SUBNET_IDS=subnet-1,subnet-2 "$@"
}

check() { # <description> <command that succeeds when the check holds...>
  local description="$1"; shift
  if "$@"; then echo "ok   - $description"; else echo "FAIL - $description"; fail=1; fi
}
# shellcheck disable=SC2329 # called through check "$@", which shellcheck cannot follow
contains() { grep -qF -- "$2" "$1"; }  # <file> <fixed string>
# shellcheck disable=SC2329 # as above
lacks() { ! grep -qF -- "$2" "$1"; }   # <file> <fixed string>

# ---- happy path: the CloudFormation call itself ----
run_release "happy path"
check "release succeeds" test "$status" -eq 0
grep 'cloudformation deploy' "$STUB_DIR/aws.log" > "$STUB_DIR/deploy_call" || true
check "acts as the CloudFormation execution role" contains "$STUB_DIR/deploy_call" "--role-arn arn:aws:iam::123456789012:role/lr-cicd-cloudformation"
# Without --tags the CLI sends an empty tag list, which strips every stack tag (final review).
check "keeps the stack's tags" contains "$STUB_DIR/deploy_call" "--tags project=licence-reclamation"
check "changes only the image parameter" contains "$STUB_DIR/deploy_call" "--parameter-overrides ImageUri=$REPO:"
check "keeps database deletion protection on" contains "$STUB_DIR/deploy_call" "DatabaseDeletionProtection=true"
# Clearing a restored stack's snapshot id would replace its database with an empty one.
check "leaves the database snapshot parameter alone" lacks "$STUB_DIR/deploy_call" "DatabaseSnapshotIdentifier"
check "reuses an image already in ECR (no docker build)" test ! -s "$STUB_DIR/docker.log"
rm -rf "$STUB_DIR"

# ---- a stack still updating (a cancelled run's update carries on in CloudFormation) ----
STATUSES='UPDATE_IN_PROGRESS\nUPDATE_IN_PROGRESS\nUPDATE_COMPLETE' run_release "stack busy"
check "waits for the running update, then deploys" test "$status" -eq 0
check "says it is waiting" contains "$STUB_DIR/out" "UPDATE_IN_PROGRESS"
first_deploy_line="$(grep -n 'cloudformation deploy' "$STUB_DIR/aws.log" | head -1 | cut -d: -f1 || true)"
last_status_line="$(grep -n 'StackStatus' "$STUB_DIR/aws.log" | tail -1 | cut -d: -f1 || true)"
check "deploys only after the stack settled" test "${last_status_line:-999}" -lt "${first_deploy_line:-0}"
rm -rf "$STUB_DIR"

# ---- the site does not come up: the run fails and says how to roll back ----
run_release "smoke test fails" STUB_SITE=down
check "release fails" test "$status" -ne 0
check "names the image that was live before" contains "$STUB_DIR/out" "$PREVIOUS_IMAGE"
check "says how to roll back" contains "$STUB_DIR/out" "Run workflow"
rm -rf "$STUB_DIR"

# ---- AWS refuses (expired credentials, missing permission): report that, not "does not exist" ----
run_release "access denied" STUB_DESCRIBE_ERROR="An error occurred (AccessDenied) when calling the DescribeStacks operation: not authorized"
check "release fails" test "$status" -ne 0
check "reports AWS's own error" contains "$STUB_DIR/out" "AccessDenied"
check "does not claim the stack is missing" lacks "$STUB_DIR/out" "does not exist"
rm -rf "$STUB_DIR"

# ---- a new image, and a registry that throttles the first build ----
run_release "build retried" STUB_IMAGE_MISSING=1 STUB_BUILD_FAILURES=1
check "release succeeds after a failed build" test "$status" -eq 0
check "retried the build" test "$(grep -c '^docker build' "$STUB_DIR/docker.log")" -eq 2
# One image per tag: no provenance attestation children for the lifecycle rule to count.
check "builds without provenance attestations" contains "$STUB_DIR/docker.log" "--provenance=false"
rm -rf "$STUB_DIR"

# ---- release from a dirty tree: refused (an ECR lifecycle rule may delete a dirty image) ----
run_release "release from a dirty tree" STUB_DIRTY=1
check "release fails" test "$status" -ne 0
check "says how to override" contains "$STUB_DIR/out" "ALLOW_DIRTY=1"
check "never touches the stack" test ! -s "$STUB_DIR/deploy_calls"
rm -rf "$STUB_DIR"

# ==== deploy.sh ====

# ---- the very first create: no deletion protection until it succeeds, then on ----
run_deploy "first deploy" STUB_APP_STACK_MISSING=1
check "deploy succeeds" test "$status" -eq 0
check "deploys twice: the create, then protection on" test "$(wc -l < "$STUB_DIR/deploy_calls")" -eq 2
head -n 1 "$STUB_DIR/deploy_calls" > "$STUB_DIR/create_call"
tail -n 1 "$STUB_DIR/deploy_calls" > "$STUB_DIR/protect_call"
check "creates without deletion protection" contains "$STUB_DIR/create_call" "DatabaseDeletionProtection=false"
check "then turns it on" contains "$STUB_DIR/protect_call" "DatabaseDeletionProtection=true"
check "acts as the CloudFormation execution role" contains "$STUB_DIR/create_call" "--role-arn arn:aws:iam::123456789012:role/lr-cicd-cloudformation"
check "keeps the stack's tags" contains "$STUB_DIR/create_call" "--tags project=licence-reclamation"
check "does not restore a snapshot unless asked" lacks "$STUB_DIR/deploy_calls" "DatabaseSnapshotIdentifier"
rm -rf "$STUB_DIR"

# ---- any later deploy: protection stays on throughout ----
run_deploy "later deploy"
check "deploy succeeds" test "$status" -eq 0
check "deploys once" test "$(wc -l < "$STUB_DIR/deploy_calls")" -eq 1
check "keeps deletion protection on" contains "$STUB_DIR/deploy_calls" "DatabaseDeletionProtection=true"
rm -rf "$STUB_DIR"

# ---- a failed first create left behind: refused, with the way out ----
STATUSES='ROLLBACK_COMPLETE' run_deploy "stack left by a failed create"
check "deploy fails" test "$status" -ne 0
check "names the state" contains "$STUB_DIR/out" "ROLLBACK_COMPLETE"
check "points at the README" contains "$STUB_DIR/out" "A failed first deploy"
check "never touches the stack" test ! -s "$STUB_DIR/deploy_calls"
rm -rf "$STUB_DIR"

# ---- a restore from a snapshot, asked for explicitly ----
run_deploy "restore" DB_SNAPSHOT_ID=lr-restore-2026-10-01
check "deploy succeeds" test "$status" -eq 0
check "passes the snapshot" contains "$STUB_DIR/deploy_calls" "DatabaseSnapshotIdentifier=lr-restore-2026-10-01"
check "says the database is replaced" contains "$STUB_DIR/out" "REPLACED"
rm -rf "$STUB_DIR"

# ---- a dirty tree: refused before anything is built or deployed ----
run_deploy "dirty tree" STUB_DIRTY=1 STUB_IMAGE_MISSING=1
check "deploy fails" test "$status" -ne 0
check "says why and how to override" contains "$STUB_DIR/out" "ALLOW_DIRTY=1"
check "builds nothing" test ! -s "$STUB_DIR/docker.log"
check "never touches the stack" test ! -s "$STUB_DIR/deploy_calls"
rm -rf "$STUB_DIR"

# ---- a dirty tree, deliberately allowed: deploys a -dirty- image ----
run_deploy "dirty tree allowed" STUB_DIRTY=1 STUB_IMAGE_MISSING=1 ALLOW_DIRTY=1
check "deploy succeeds" test "$status" -eq 0
check "tags the image as dirty" contains "$STUB_DIR/deploy_calls" "ImageUri=$REPO:abcdef123456-dirty-"
rm -rf "$STUB_DIR"

exit "$fail"
