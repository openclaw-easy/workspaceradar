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
# Optional: DB_SNAPSHOT_ID rebuilds the database from that snapshot, REPLACING the instance
# (README, "Restoring the database"). Left unset, the stack keeps whatever it had.
# Optional: DB_SUBNET_IDS, subnets for the database only (more zones than the load balancer).
# Optional: REDIRECT_DOMAIN_NAME, a second name answered with a 301 to DOMAIN_NAME (the certificate
# must cover it).
# Optional: CONTACT_FORWARD_TO, the mailbox contact-form messages go to (README, "Contact form").
# Left unset, the stack keeps whatever it had (off on a first create).
# Refuses a working tree with uncommitted changes unless ALLOW_DIRTY=1.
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

# A first create runs without database deletion protection: if it fails, its rollback can then
# delete the new, empty database instead of leaving the stack stuck in ROLLBACK_FAILED. It is
# switched on as soon as the create has succeeded (below).
if stack_exists "$APP_STACK"; then
  FIRST_CREATE=false
  STATUS="$("${AWS[@]}" cloudformation describe-stacks --stack-name "$APP_STACK" --query "Stacks[0].StackStatus" --output text)"
  case "$STATUS" in
    ROLLBACK_COMPLETE|ROLLBACK_FAILED|DELETE_FAILED)
      echo "Stack $APP_STACK is $STATUS, left by a failed first create (or delete). It cannot be updated, only deleted." >&2
      echo "Read its events, then follow README.md, \"A failed first deploy\", and run this again." >&2
      exit 1 ;;
  esac
  wait_until_stack_idle "$APP_STACK"
else
  FIRST_CREATE=true
fi

REPO_URI="$(stack_output "$BOOTSTRAP_STACK" ImageRepositoryUri)"
EXECUTION_ROLE="$(stack_output "$BOOTSTRAP_STACK" CloudFormationExecutionRoleArn)"
ROLE_BOUNDARY="$(stack_output "$BOOTSTRAP_STACK" AppRoleBoundaryArn)"
TAG="$(commit_tag)"
push_image "$REPO_URI" "$TAG"

SNAPSHOT_OVERRIDE=()
if [[ -n "${DB_SNAPSHOT_ID:-}" ]]; then
  echo "==> DB_SNAPSHOT_ID is set: the database will be REPLACED by a restore of $DB_SNAPSHOT_ID"
  SNAPSHOT_OVERRIDE=(DatabaseSnapshotIdentifier="$DB_SNAPSHOT_ID")
fi

DB_SUBNETS_OVERRIDE=()
if [[ -n "${DB_SUBNET_IDS:-}" ]]; then
  DB_SUBNETS_OVERRIDE=(DatabaseSubnetIds="$DB_SUBNET_IDS")
fi

REDIRECT_OVERRIDE=()
if [[ -n "${REDIRECT_DOMAIN_NAME:-}" ]]; then
  REDIRECT_OVERRIDE=(RedirectDomainName="$REDIRECT_DOMAIN_NAME")
fi

CONTACT_OVERRIDE=()
if [[ -n "${CONTACT_FORWARD_TO:-}" ]]; then
  CONTACT_OVERRIDE=(ContactForwardTo="$CONTACT_FORWARD_TO")
fi

deploy_stack() { # <database deletion protection: true|false>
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
      PermissionsBoundaryArn="$ROLE_BOUNDARY" \
      DatabaseDeletionProtection="$1" \
      ${SNAPSHOT_OVERRIDE[@]+"${SNAPSHOT_OVERRIDE[@]}"} \
      ${CONTACT_OVERRIDE[@]+"${CONTACT_OVERRIDE[@]}"} \
      ${REDIRECT_OVERRIDE[@]+"${REDIRECT_OVERRIDE[@]}"} \
      ${DB_SUBNETS_OVERRIDE[@]+"${DB_SUBNETS_OVERRIDE[@]}"}
}

if [[ "$FIRST_CREATE" == true ]]; then
  echo "==> Creating stack $APP_STACK (the database takes ~10 minutes; deletion protection off until it succeeds)"
  deploy_stack false
  wait_for_service
  echo "==> Turning on database deletion protection"
  deploy_stack true || {
    echo "The stack is up, but deletion protection is still OFF. Run this script again to turn it on." >&2
    exit 1
  }
else
  echo "==> Updating stack $APP_STACK"
  deploy_stack true
  wait_for_service
fi

echo
echo "Deployed $REPO_URI:$TAG"
echo "Load balancer: $(stack_output "$APP_STACK" LoadBalancerDnsName)"
echo "Point $DOMAIN_NAME at it (CNAME), then check https://$DOMAIN_NAME/actuator/health/liveness"
echo "Logs: aws --profile $PROFILE --region $REGION logs tail $(stack_output "$APP_STACK" LogGroupName) --follow"
