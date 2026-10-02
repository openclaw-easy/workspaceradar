# Shared by deploy.sh (first deploy, by hand) and release.sh (every deploy after, from CI).
# Sourced, not run. Callers set: AWS (the aws command as an array, region included) and ROOT
# (the repository root).

APP_STACK="licence-reclamation"
BOOTSTRAP_STACK="licence-reclamation-cicd"
# Passed on EVERY stack deploy. Leaving --tags out does not keep the tags: the CLI then sends an
# empty list, which CloudFormation reads as "remove all tags" from the stack and its resources.
# shellcheck disable=SC2034 # used by deploy.sh and release.sh, which source this file
STACK_TAGS="project=licence-reclamation"

# One output of a stack, or the empty string.
stack_output() { # <stack> <output key>
  "${AWS[@]}" cloudformation describe-stacks --stack-name "$1" \
    --query "Stacks[0].Outputs[?OutputKey=='$2'].OutputValue" --output text
}

# One parameter's current value in the app stack.
app_parameter() { # <parameter key>
  "${AWS[@]}" cloudformation describe-stacks --stack-name "$APP_STACK" \
    --query "Stacks[0].Parameters[?ParameterKey=='$1'].ParameterValue" --output text
}

# True when the stack exists, false when AWS says it does not. Any other failure (expired
# credentials, a missing permission, no network) stops the script with AWS's own message,
# rather than being mistaken for "does not exist".
stack_exists() { # <stack>
  local err
  if err="$("${AWS[@]}" cloudformation describe-stacks --stack-name "$1" 2>&1 >/dev/null)"; then
    return 0
  fi
  [[ "$err" == *"does not exist"* ]] && return 1
  echo "Could not read stack $1: $err" >&2
  exit 1
}

require_bootstrap() {
  stack_exists "$BOOTSTRAP_STACK" || {
    echo "Stack $BOOTSTRAP_STACK does not exist -- create it first (infra/aws/README.md, one-time setup)" >&2
    exit 1
  }
}

# A deploy cannot start while the stack is still changing -- which it is after a cancelled or
# timed-out run, because CloudFormation carries on without the runner. Waits up to 30 minutes.
wait_until_stack_idle() { # <stack>
  local status
  for _ in $(seq 1 120); do
    status="$("${AWS[@]}" cloudformation describe-stacks --stack-name "$1" --query "Stacks[0].StackStatus" --output text)"
    [[ "$status" == *_IN_PROGRESS ]] || return 0
    echo "==> $1 is $status; waiting for it to finish before deploying"
    sleep 15
  done
  echo "Stack $1 is still $status after 30 minutes -- look at its events in the CloudFormation console" >&2
  return 1
}

# The image tag for the checked-out commit. A dirty tree is refused: ECR keeps only the 3
# newest dirty builds (bootstrap.yaml), so a dirty image left live could be deleted under the
# running service, and nothing in git says what it contained. ALLOW_DIRTY=1 overrides that
# for a throwaway test; the tag then gets a unique suffix, so it can never pass for the commit.
commit_tag() {
  local tag
  tag="$(git -C "$ROOT" rev-parse --short=12 HEAD)"
  if [[ -n "$(git -C "$ROOT" status --porcelain)" ]]; then
    if [[ "${ALLOW_DIRTY:-}" != "1" ]]; then
      echo "The working tree has uncommitted changes -- commit or stash them, then deploy again." >&2
      echo "(ALLOW_DIRTY=1 deploys them anyway, as a short-lived -dirty- image ECR may delete.)" >&2
      return 1
    fi
    tag="$tag-dirty-$(date +%s)"
  fi
  echo "$tag"
}

# Builds and pushes <repository uri>:<tag>, unless that tag is already in ECR -- a rollback
# to an earlier release then redeploys the exact image it shipped, without a rebuild.
push_image() { # <repository uri> <tag>
  local repo_uri="$1" tag="$2" repo_name="${1#*/}" registry="${1%%/*}"
  if "${AWS[@]}" ecr describe-images --repository-name "$repo_name" --image-ids "imageTag=$tag" >/dev/null 2>&1; then
    echo "==> $repo_uri:$tag is already in ECR; not rebuilding"
    return
  fi
  echo "==> Building $repo_uri:$tag (linux/amd64, what Fargate runs)"
  # --provenance=false: one image per tag, with no attestation manifests for the ECR lifecycle
  # rule to count. Retried because anonymous base-image pulls from shared CI runners can be
  # throttled (public.ecr.aws); a real build error fails all three times.
  local attempt
  for attempt in 1 2 3; do
    docker build --platform linux/amd64 --provenance=false -t "$repo_uri:$tag" "$ROOT" && break
    [[ "$attempt" == 3 ]] && { echo "Image build failed three times" >&2; return 1; }
    echo "==> Build attempt $attempt failed; retrying in 20 s"
    sleep 20
  done
  "${AWS[@]}" ecr get-login-password | docker login --username AWS --password-stdin "$registry" >/dev/null
  docker push "$repo_uri:$tag"
}

# Waits until the service runs only the new task definition, or fails.
wait_for_service() {
  echo "==> Waiting for the service to settle"
  "${AWS[@]}" ecs wait services-stable \
    --cluster "$(stack_output "$APP_STACK" ClusterName)" --services "$(stack_output "$APP_STACK" ServiceName)"
}

# The deploy is only done when the public URL answers: through DNS, TLS and the load balancer.
smoke_test() { # <domain>
  local url="https://$1/actuator/health/liveness"
  echo "==> Smoke test: $url"
  local body
  for _ in $(seq 1 10); do
    # Read the whole body first: piping curl into `grep -q` lets grep exit early, and the
    # SIGPIPE curl then gets fails the pipeline under pipefail on a healthy site.
    body="$(curl -fsS --max-time 10 "$url" 2>/dev/null || true)"
    if [[ "$body" == *'"status":"UP"'* ]]; then
      curl -fsS --max-time 10 -o /dev/null "https://$1/" && { echo "    UP"; return 0; }
    fi
    sleep 6
  done
  echo "Smoke test failed: $url did not answer UP within a minute" >&2
  return 1
}
