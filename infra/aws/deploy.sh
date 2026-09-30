#!/usr/bin/env bash
# Build the image, push it to ECR, and create or update the production stack in eu-west-1.
#
#   DOMAIN_NAME=app.example.com \
#   CERTIFICATE_ARN=arn:aws:acm:eu-west-1:...:certificate/... \
#   ALARM_EMAIL=ops@example.com \
#   ./deploy.sh <aws-profile>
#
# Optional: VPC_ID and SUBNET_IDS (comma-separated, two or more public subnets in different
# zones). Without them the account's default VPC and its subnets are used.
#
# Idempotent: re-running deploys the current commit. One-time setup (the certificate, the app
# secret, Google's redirect URI) is in README.md and is checked, not created, here.
set -euo pipefail

PROFILE="${1:?usage: ./deploy.sh <aws-profile>}"
: "${DOMAIN_NAME:?set DOMAIN_NAME, e.g. app.example.com}"
: "${CERTIFICATE_ARN:?set CERTIFICATE_ARN (an ACM certificate for DOMAIN_NAME in eu-west-1)}"
: "${ALARM_EMAIL:?set ALARM_EMAIL}"

REGION="eu-west-1"
STACK="licence-reclamation"
REPOSITORY="licence-reclamation"
APP_SECRET="licence-reclamation/app"
TAGS=(Key=project,Value=licence-reclamation)
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
AWS=(aws --profile "$PROFILE" --region "$REGION")

echo "==> Who am I deploying as?"
ACCOUNT="$("${AWS[@]}" sts get-caller-identity --query Account --output text)"
"${AWS[@]}" sts get-caller-identity --query Arn --output text

echo "==> Checking the one-time setup (README.md)"
APP_SECRET_ARN="$("${AWS[@]}" secretsmanager describe-secret --secret-id "$APP_SECRET" --query ARN --output text)" || {
  echo "Missing secret $APP_SECRET -- create it first, see README.md" >&2; exit 1; }
CERT_STATUS="$("${AWS[@]}" acm describe-certificate --certificate-arn "$CERTIFICATE_ARN" --query Certificate.Status --output text)"
[[ "$CERT_STATUS" == "ISSUED" ]] || { echo "Certificate is $CERT_STATUS, not ISSUED -- finish its DNS validation first" >&2; exit 1; }

if [[ -z "${VPC_ID:-}" ]]; then
  VPC_ID="$("${AWS[@]}" ec2 describe-vpcs --filters Name=isDefault,Values=true --query 'Vpcs[0].VpcId' --output text)"
  [[ "$VPC_ID" != "None" ]] || { echo "No default VPC in $REGION -- set VPC_ID and SUBNET_IDS" >&2; exit 1; }
fi
if [[ -z "${SUBNET_IDS:-}" ]]; then
  SUBNET_IDS="$("${AWS[@]}" ec2 describe-subnets --filters "Name=vpc-id,Values=$VPC_ID" Name=default-for-az,Values=true \
    --query 'Subnets[].SubnetId' --output text | tr '\t' ',')"
fi
echo "    VPC $VPC_ID, subnets $SUBNET_IDS"

echo "==> Validating the template"
"${AWS[@]}" cloudformation validate-template --template-body "file://$HERE/template.yaml" >/dev/null

echo "==> Making sure the image repository exists"
if ! "${AWS[@]}" ecr describe-repositories --repository-names "$REPOSITORY" >/dev/null 2>&1; then
  "${AWS[@]}" ecr create-repository --repository-name "$REPOSITORY" --tags "${TAGS[@]}" \
    --image-scanning-configuration scanOnPush=true --encryption-configuration encryptionType=AES256 >/dev/null
  "${AWS[@]}" ecr put-lifecycle-policy --repository-name "$REPOSITORY" --lifecycle-policy-text \
    '{"rules":[{"rulePriority":1,"description":"keep the last 20 images","selection":{"tagStatus":"any","countType":"imageCountMoreThan","countNumber":20},"action":{"type":"expire"}}]}' >/dev/null
fi
REGISTRY="$ACCOUNT.dkr.ecr.$REGION.amazonaws.com"

# A tag per commit, so a rollback is "deploy that tag again". A dirty tree gets a suffix, so an
# image built from uncommitted changes can never pass for the commit.
TAG="$(git -C "$ROOT" rev-parse --short HEAD)"
[[ -z "$(git -C "$ROOT" status --porcelain)" ]] || TAG="$TAG-dirty-$(date +%s)"
IMAGE="$REGISTRY/$REPOSITORY:$TAG"

echo "==> Building $IMAGE (linux/amd64, what Fargate runs here)"
docker build --platform linux/amd64 -t "$IMAGE" "$ROOT"
"${AWS[@]}" ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null
docker push "$IMAGE"

echo "==> Creating/updating stack $STACK (the database takes ~10 minutes the first time)"
"${AWS[@]}" cloudformation deploy \
  --stack-name "$STACK" \
  --template-file "$HERE/template.yaml" \
  --capabilities CAPABILITY_IAM \
  --tags project=licence-reclamation \
  --no-fail-on-empty-changeset \
  --parameter-overrides \
    DomainName="$DOMAIN_NAME" \
    CertificateArn="$CERTIFICATE_ARN" \
    ImageUri="$IMAGE" \
    VpcId="$VPC_ID" \
    SubnetIds="$SUBNET_IDS" \
    AppSecretArn="$APP_SECRET_ARN" \
    AlarmEmail="$ALARM_EMAIL"

out() { "${AWS[@]}" cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text; }

echo "==> Waiting for the service to settle on the new image"
"${AWS[@]}" ecs wait services-stable --cluster "$(out ClusterName)" --services "$(out ServiceName)"

echo
echo "Deployed $IMAGE"
echo "Load balancer: $(out LoadBalancerDnsName)"
echo "Point $DOMAIN_NAME at it (CNAME), then check https://$DOMAIN_NAME/actuator/health/liveness"
echo "Logs: aws --profile $PROFILE --region $REGION logs tail $(out LogGroupName) --follow"
