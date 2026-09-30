#!/usr/bin/env bash
# SUPERSEDED by infra/aws, where the jar serves the frontend (see infra/aws/README.md).
# Remove everything deploy.sh created: empties the bucket (CloudFormation cannot delete a
# non-empty one), then deletes the stack. Touches nothing outside that one stack.
#
#   ./teardown.sh <aws-profile>
set -euo pipefail

PROFILE="${1:?usage: ./teardown.sh <aws-profile>}"
REGION="eu-central-1"
STACK="licence-reclamation-static"
AWS=(aws --profile "$PROFILE" --region "$REGION")

BUCKET="$("${AWS[@]}" cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].Outputs[?OutputKey=='BucketName'].OutputValue" --output text)"

echo "==> Emptying s3://$BUCKET"
"${AWS[@]}" s3 rm "s3://$BUCKET/" --recursive

echo "==> Deleting stack $STACK (CloudFront takes a while to disable and delete)"
"${AWS[@]}" cloudformation delete-stack --stack-name "$STACK"
"${AWS[@]}" cloudformation wait stack-delete-complete --stack-name "$STACK"
echo "Removed."
