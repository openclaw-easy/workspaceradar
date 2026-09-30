# Production deployment: AWS `eu-west-1`

One CloudFormation stack (`template.yaml`) and one script (`deploy.sh`). It runs the whole product as
one container: the React bundle, the API and the OAuth callback on a single origin, which is what the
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

## Deploy

Docker must be running. From a clean checkout of the commit you want live:

```sh
DOMAIN_NAME=app.example.com \
CERTIFICATE_ARN=arn:aws:acm:eu-west-1:123456789012:certificate/... \
ALARM_EMAIL=you@example.com \
./infra/aws/deploy.sh <aws-profile>
```

It checks the certificate and the secret, builds the image for `linux/amd64`, pushes it to ECR
tagged with the commit, creates or updates the stack, and waits until the service is stable. The
first run takes about 15 minutes, mostly for the database.

Then:
1. Point `DOMAIN_NAME` at the load balancer name it prints (a CNAME, or a Route 53 alias).
2. Confirm the alarm subscription email AWS sends to `ALARM_EMAIL`.
3. Check `https://app.example.com/actuator/health/liveness` answers `{"status":"UP"}`, then connect a
   test domain.

**Rolling back:** deploy the previous commit again (each image is tagged with its commit). A deploy
whose task never becomes healthy is rolled back automatically (ECS deployment circuit breaker).

**Logs:** `aws --profile P --region eu-west-1 logs tail /licence-reclamation/app --follow`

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
- **A deploy interrupts running scans after a 60-second grace.** They are marked abandoned at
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
