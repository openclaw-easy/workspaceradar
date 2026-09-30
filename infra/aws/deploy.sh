#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# The FIRST deploy, and any deploy that changes the domain, certificate, network or alarm
# address. Every routine deploy after that is the Deploy workflow (release.sh), from a tag.
#
#   DOMAIN_NAME=app.example.com \
#   CERTIFICATE_ARN=arn:aws:acm:eu-west-1:...:certificate/... \
#   ALARM_EMAIL=ops@example.com \
#   ./deploy.sh <aws-profile>
#
# Optional: VPC_ID and SUBNET_IDS (comma-separated, two or more public subnets in different
# zones). Without them the account's default VPC and its subnets are used.
#
# Needs the bootstrap stack (bootstrap.yaml) first: it owns the image repository and the role
# CloudFormation acts as. One-time setup is in README.md and is checked, not created, here.
set -euo pipefail

PROFILE="${1:?usage: ./deploy.sh <aws-profile>}"
: "${DOMAIN_NAME:?set DOMAIN_NAME, e.g. app.example.com}"
: "${CERTIFICATE_ARN:?set CERTIFICATE_ARN (an ACM certificate for DOMAIN_NAME in eu-west-1)}"
: "${ALARM_EMAIL:?set ALARM_EMAIL}"

REGION="eu-west-1"
APP_SECRET="licence-reclamation/app"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
AWS=(aws --profile "$PROFILE" --region "$REGION")
# shellcheck source=lib.sh
source "$HERE/lib.sh"

echo "==> Who am I deploying as?"
"${AWS[@]}" sts get-caller-identity --query Arn --output text

echo "==> Checking the one-time setup (README.md)"
require_bootstrap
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

REPO_URI="$(stack_output "$BOOTSTRAP_STACK" ImageRepositoryUri)"
EXECUTION_ROLE="$(stack_output "$BOOTSTRAP_STACK" CloudFormationExecutionRoleArn)"
ROLE_BOUNDARY="$(stack_output "$BOOTSTRAP_STACK" AppRoleBoundaryArn)"
TAG="$(commit_tag)"
push_image "$REPO_URI" "$TAG"

echo "==> Creating/updating stack $APP_STACK (the database takes ~10 minutes the first time)"
# --role-arn: the stack remembers it, so the Deploy workflow's updates run as the same role.
"${AWS[@]}" cloudformation deploy \
  --stack-name "$APP_STACK" \
  --template-file "$HERE/template.yaml" \
  --role-arn "$EXECUTION_ROLE" \
  --capabilities CAPABILITY_IAM \
  --tags "$STACK_TAGS" \
  --no-fail-on-empty-changeset \
  --parameter-overrides \
    DomainName="$DOMAIN_NAME" \
    CertificateArn="$CERTIFICATE_ARN" \
    ImageUri="$REPO_URI:$TAG" \
    VpcId="$VPC_ID" \
    SubnetIds="$SUBNET_IDS" \
    AppSecretArn="$APP_SECRET_ARN" \
    AlarmEmail="$ALARM_EMAIL" \
    PermissionsBoundaryArn="$ROLE_BOUNDARY"

wait_for_service

echo
echo "Deployed $REPO_URI:$TAG"
echo "Load balancer: $(stack_output "$APP_STACK" LoadBalancerDnsName)"
echo "Point $DOMAIN_NAME at it (CNAME), then check https://$DOMAIN_NAME/actuator/health/liveness"
echo "Logs: aws --profile $PROFILE --region $REGION logs tail $(stack_output "$APP_STACK" LogGroupName) --follow"
