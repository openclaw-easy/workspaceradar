#!/usr/bin/env bash
# SUPERSEDED by infra/aws, where the jar serves the frontend (see infra/aws/README.md).
# Deploy the static frontend to S3 + CloudFront in eu-central-1.
#
#   ./deploy.sh <aws-profile>
#
# Idempotent: re-running updates the stack and re-uploads the site. Creates nothing outside the
# one CloudFormation stack below, and every resource in it is tagged project=licence-reclamation.
set -euo pipefail

PROFILE="${1:?usage: ./deploy.sh <aws-profile>}"
REGION="eu-central-1"
STACK="licence-reclamation-static"
HERE="$(cd "$(dirname "$0")" && pwd)"
FRONTEND="$HERE/../../frontend"
AWS=(aws --profile "$PROFILE" --region "$REGION")

echo "==> Who am I deploying as?"
"${AWS[@]}" sts get-caller-identity --query '[Account,Arn]' --output text

echo "==> Validating the template with CloudFormation"
"${AWS[@]}" cloudformation validate-template --template-body "file://$HERE/template.yaml" >/dev/null

echo "==> Confirming the AWS managed CloudFront policies the template names really exist"
# Written from memory; a wrong id fails the stack mid-create, which is slower to diagnose.
"${AWS[@]}" cloudfront get-cache-policy --id 658327ea-f89d-4fab-a63d-7e88639e58f6 \
  --query 'CachePolicy.CachePolicyConfig.Name' --output text
"${AWS[@]}" cloudfront get-response-headers-policy --id 67f7725c-6f97-4210-82d7-5512b31e9d03 \
  --query 'ResponseHeadersPolicy.ResponseHeadersPolicyConfig.Name' --output text

echo "==> Building the frontend"
(cd "$FRONTEND" && npm ci --silent && npm run build --silent)

echo "==> Creating/updating stack $STACK (CloudFront takes several minutes the first time)"
"${AWS[@]}" cloudformation deploy \
  --stack-name "$STACK" \
  --template-file "$HERE/template.yaml" \
  --tags project=licence-reclamation \
  --no-fail-on-empty-changeset

out() { "${AWS[@]}" cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text; }
BUCKET="$(out BucketName)"
DIST="$(out DistributionId)"
URL="$(out Url)"

echo "==> Uploading the site to s3://$BUCKET"
# Hashed assets never change under the same name: cache for a year.
"${AWS[@]}" s3 sync "$FRONTEND/dist/" "s3://$BUCKET/" --delete \
  --exclude index.html --exclude "fonts/*" \
  --cache-control "public, max-age=31536000, immutable"
# Fonts get their content type set explicitly rather than guessed from the extension: older AWS
# CLI versions guess .woff2 as binary/octet-stream, and browsers are strict about font
# responses. Not content-hashed, so a day's cache rather than a year's.
"${AWS[@]}" s3 sync "$FRONTEND/dist/fonts/" "s3://$BUCKET/fonts/" --delete \
  --exclude "*" --include "*.woff2" \
  --content-type "font/woff2" --cache-control "public, max-age=86400"
"${AWS[@]}" s3 cp "$FRONTEND/dist/fonts/OFL.txt" "s3://$BUCKET/fonts/OFL.txt" \
  --content-type "text/plain; charset=utf-8"
# index.html names the current hashed assets, so it must never be served stale.
"${AWS[@]}" s3 cp "$FRONTEND/dist/index.html" "s3://$BUCKET/index.html" \
  --cache-control "no-cache" --content-type "text/html; charset=utf-8"

echo "==> Invalidating index.html at the edge"
"${AWS[@]}" cloudfront create-invalidation --distribution-id "$DIST" \
  --paths "/" "/index.html" --query 'Invalidation.Id' --output text

echo
echo "Deployed: $URL"
