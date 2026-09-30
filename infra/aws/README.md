# Production deployment: AWS `eu-west-1`

The app stack (`template.yaml`) is created by `deploy.sh`, and after that released from GitHub
Actions (`release.sh`, "Releasing" below). A one-time bootstrap stack (`bootstrap.yaml`) lets GitHub
deploy without stored AWS keys. It runs the whole product as one container: the React bundle, the API and the OAuth callback on a single origin, which is what the
`__Host-SESSION` cookie and the same-origin write check rely on.

```
browser ──HTTPS──▶ load balancer (TLS, HTTP→HTTPS redirect)
                        │ :8080, only from the load balancer
                        ▼
                   Fargate task: the jar (1 task)
                        │ :5432, only from the task
                        ▼
                   RDS Postgres 16 (private, encrypted, 7-day backups)
```

**Not yet deployed or run against AWS.** `cfn-lint` passes, and the image builds and runs locally.
It was checked against a Postgres 16 container: health checks, the page, the API, a non-root user,
an 800 MB heap in 1 GB, and a graceful `docker stop`. But no stack has been created, so expect to
fix something on the first deploy.

`infra/aws-static/` (S3 + CloudFront in `eu-central-1`, frontend only) predates this and is
superseded: the jar already serves the frontend. If that stack exists, remove it with its own
`teardown.sh` once this one is live.

## Cost

About **€55–65 a month** at rest: load balancer ~€18, Fargate 0.5 vCPU / 1 GB ~€18, RDS
`db.t4g.micro` with 20 GB ~€16, public IPv4 addresses ~€8, plus small amounts for Secrets Manager,
CloudWatch and ECR. There is no NAT gateway: the task sits in a public subnet with a public
address, and its security group accepts traffic only from the load balancer.

## One-time setup

0. **The CI/CD bootstrap stack**, once per AWS account. It owns the image repository, the role
   CloudFormation acts as, and the role GitHub Actions assumes (no AWS keys are stored in GitHub):
   ```sh
   aws --profile P --region eu-west-1 cloudformation deploy --stack-name licence-reclamation-cicd \
     --template-file infra/aws/bootstrap.yaml --capabilities CAPABILITY_NAMED_IAM --tags project=licence-reclamation
   # If the account already has GitHub's OIDC provider (another project), add:
   #   --parameter-overrides ExistingOidcProviderArn=arn:aws:iam::<account>:oidc-provider/token.actions.githubusercontent.com
   gh variable set AWS_DEPLOY_ROLE_ARN --body "$(aws --profile P --region eu-west-1 cloudformation describe-stacks \
     --stack-name licence-reclamation-cicd --query "Stacks[0].Outputs[?OutputKey=='DeployRoleArn'].OutputValue" --output text)"
   ```
1. **A domain name** you control, for example `app.example.com`.
2. **A certificate** for it in ACM, **in `eu-west-1`**, validated by DNS. Wait until it says *Issued*.
   ```sh
   aws --profile P --region eu-west-1 acm request-certificate --domain-name app.example.com --validation-method DNS
   ```
3. **The Google OAuth client** (GCP console → APIs & Services → Credentials): add
   `https://app.example.com/oauth2/callback` as an authorised redirect URI.
4. **The app secret**, which holds the Google client and the key that encrypts every stored refresh
   token:
   ```sh
   LR_TOKEN_KEY="$(openssl rand -base64 32)"
   echo "$LR_TOKEN_KEY"   # store this somewhere safe OUTSIDE AWS too
   aws --profile P --region eu-west-1 secretsmanager create-secret --name licence-reclamation/app \
     --tags Key=project,Value=licence-reclamation \
     --secret-string "{\"GOOGLE_CLIENT_ID\":\"...\",\"GOOGLE_CLIENT_SECRET\":\"...\",\"LR_TOKEN_KEY\":\"$LR_TOKEN_KEY\"}"
   ```
   **If `LR_TOKEN_KEY` is lost, every connected customer has to connect again.** Rotating it is
   supported (`LR_TOKEN_KEY_ID`, `LR_RETIRED_TOKEN_KEYS`; see the main README).

## First deploy (by hand)

Use this for the first deploy, and for changes to the domain, certificate, network or alarm
address. Every other deploy is a release (below).

Docker must be running. From a clean checkout of the commit you want live:

```sh
DOMAIN_NAME=app.example.com \
CERTIFICATE_ARN=arn:aws:acm:eu-west-1:123456789012:certificate/... \
ALARM_EMAIL=you@example.com \
./infra/aws/deploy.sh <aws-profile>
```

It checks the bootstrap stack, the certificate and the secret, builds the image for `linux/amd64`, pushes it to ECR
tagged with the commit, creates or updates the stack, and waits until the service is stable. The
first run takes about 15 minutes, mostly for the database.

Then:
1. Point `DOMAIN_NAME` at the load balancer name it prints (a CNAME, or a Route 53 alias).
2. Confirm the alarm subscription email AWS sends to `ALARM_EMAIL`.
3. Check `https://app.example.com/actuator/health/liveness` answers `{"status":"UP"}`, then connect a
   test domain.

**Rolling back:** see Releasing below. A deploy whose task never becomes healthy is rolled back
automatically (ECS deployment circuit breaker).

**Logs:** `aws --profile P --region eu-west-1 logs tail /licence-reclamation/app --follow`

## Releasing (CI/CD)

Every push runs **CI** (`.github/workflows/ci.yml`): the backend check, the frontend build, lint
and tests, and the image build. To deploy what is on `master`:

```sh
git tag v0.3.0 && git push origin v0.3.0
gh run watch "$(gh run list --workflow Deploy --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```

The **Deploy** workflow runs CI again on the tag, pushes the image (tagged with the commit), and
updates the stack as the CloudFormation execution role. The stack gets **that tag's whole
`template.yaml`**, with its image as `ImageUri`; every other parameter keeps its value. It waits
for the service, then fails unless `https://<domain>/actuator/health/liveness` answers UP and the
home page loads. If the stack is still busy (a cancelled run's update carries on in
CloudFormation), it waits up to 30 minutes first.

- **Rolling back:** Actions → Deploy → Run workflow → choose the earlier tag. Its image is already
  in ECR (tags are immutable), so nothing is rebuilt. Because the tag's own template is applied,
  this also rolls back any infrastructure change made since. It only works for tags that contain
  `deploy.yml`, and for the last 20 images kept in ECR.
- **A failed smoke test is not rolled back automatically.** The run goes red and prints the image
  that was live before. The cause can be DNS or the certificate, which a redeploy would not fix,
  so decide, then roll back as above if the release is at fault.
- **One release at a time.** A deploy never runs alongside another, and GitHub keeps only the
  **newest** waiting run: push `v1.2` and `v1.3` during a deploy, and only `v1.3` deploys (it
  contains `v1.2`). Push tags one by one: GitHub starts nothing when more than three tags are
  pushed at once (`git push --tags`).
- **Deploying `master` without a tag:** Actions → Deploy → Run workflow → `master`.
- **Refused:** a run from any other branch fails at the AWS step. The role trusts release tags and
  `master` only.
- **No approval gate:** GitHub Free has none for private repositories. Pushing a `v*` tag *is* the
  approval, so only tag commits that CI passed on `master`.
- **What a tag can do:** a release can change anything in the app stack, because CloudFormation
  acts with PowerUser rights there. It cannot create IAM administrator rights: the roles it may
  create carry a permissions boundary that denies IAM and STS (`bootstrap.yaml`, checked in CI by
  `tests/bootstrap_policy_test.py`). Only give push access to people you'd trust with that.

## Alarms (emailed to `ALARM_EMAIL`)

| Alarm | Means |
|---|---|
| No healthy task | The site is down |
| More than 5 server errors in 5 minutes | Something is failing for users |
| ERROR lines in the log | A failed scan, sweep or email, which never shows as a 5xx |
| Database under 2 GB free | Storage auto-grows to 100 GB, so this is early warning |

For an outside view as well, point a free uptime monitor at `/actuator/health/liveness`.

## Deliberate limits

- **One task.** The scheduled sweeps (monitoring, retention, the stale-job reaper and the digest)
  have no cross-instance lock. Two tasks would mostly be safe, but that is untested. `DesiredCount`
  stays at 1 until ShedLock or similar is added. A deploy briefly runs two tasks; that is fine.
- **Single-AZ database.** A zone outage means downtime, not data loss (backups and a final snapshot).
  `MultiAZ: true` doubles the database cost.
- **Deletion protection is on**, and deleting the stack snapshots the database first. To really
  delete it, turn protection off on the instance, then delete the stack.
- **A deploy interrupts running scans after a 60-second grace** (`scan.shutdown-grace`). They are marked abandoned at
  once, so the admin's next visit starts a fresh scan (`ScanOrchestrator.failUnfinishedScansOnShutdown`).

## Turning on AI insights or change emails later

Both are off (`AI_ENABLED`, `DIGEST_ENABLED`). The task role is empty until then. To turn them on,
add to `TaskRole` in `template.yaml`:
- **AI:** `bedrock-mantle:CreateInference` on `anthropic.claude-opus-5` in `eu-west-1`, then the
  zero-retention call and `AI_ENABLED=true` in the container's `Environment`, as the main README's
  "Deploying AI insights" says.
- **Emails:** `ses:SendEmail` on the verified sender identity. Then set `DIGEST_ENABLED`,
  `DIGEST_FROM`, `APP_BASE_URL=https://<domain>` and `DIGEST_UNSUBSCRIBE_KEY`. Put the last one in
  the app secret, not the environment.
