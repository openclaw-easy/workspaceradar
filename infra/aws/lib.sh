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

require_bootstrap() {
  "${AWS[@]}" cloudformation describe-stacks --stack-name "$BOOTSTRAP_STACK" >/dev/null 2>&1 || {
    echo "Stack $BOOTSTRAP_STACK does not exist -- create it first (infra/aws/README.md, one-time setup)" >&2
    exit 1
  }
}

# The image tag for the checked-out commit. A dirty tree gets a unique suffix, so an image
# built from uncommitted changes can never pass for the commit.
commit_tag() {
  local tag
  tag="$(git -C "$ROOT" rev-parse --short=12 HEAD)"
  [[ -z "$(git -C "$ROOT" status --porcelain)" ]] || tag="$tag-dirty-$(date +%s)"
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
  docker build --platform linux/amd64 -t "$repo_uri:$tag" "$ROOT"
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
  for _ in $(seq 1 10); do
    if curl -fsS --max-time 10 "$url" | grep -q '"status":"UP"'; then
      curl -fsS --max-time 10 -o /dev/null "https://$1/" && { echo "    UP"; return 0; }
    fi
    sleep 6
  done
  echo "Smoke test failed: $url did not answer UP within a minute" >&2
  return 1
}
