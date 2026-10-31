> **Not the live setup.** Since 2026-10-05 the site runs on one Lightsail instance
> (`infra/lightsail/README.md`), for cost. This stack was deployed once on 2026-10-05 and deleted
> the same day, database and final snapshot included. The bootstrap stack (`licence-reclamation-cicd`)
> still exists. The template is kept for a future scale-up; the notes below still apply then, except
> that the GitHub Deploy workflow now targets Lightsail (its ECS version:
> `git show 18e1245:.github/workflows/deploy.yml`; see `infra/lightsail/README.md`, "Moving back").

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

**Deployed once, on 2026-10-05,** and deleted the same day for cost (the note at the top).
`cfn-lint` passes in CI. The image runs as a non-root user, with a heap sized from container
memory (65% of 1 GB, ~665 MB, leaving room outside the heap), and stops gracefully.

`infra/aws-static/` (S3 + CloudFront in `eu-central-1`, frontend only) predates this and is
superseded: the jar already serves the frontend. If that stack still exists, remove it with its
own `teardown.sh`.

## Cost

About **€45–50 a month** at rest, as deployed (minimal-cost choices, 2026-10-05): load balancer
~€18, **Fargate Spot** 0.5 vCPU / 1 GB ~€6 (regular Fargate ~€18, the `FargateCapacity` parameter),
RDS `db.t4g.micro` with 20 GB ~€16, public IPv4 addresses ~€10 (the load balancer in **two** subnets
plus the task), plus small amounts for Secrets Manager, CloudWatch, ECR and the Route 53 zones.
**Spot** means AWS can reclaim the task with two minutes' notice; ECS starts a replacement, so
expect the odd minute or two of downtime. Use `FARGATE` once there is paying traffic. The next
saving would be removing the load balancer, which needs TLS and health handling inside the app: a
bigger change, not done. There is no NAT gateway: the task sits in a public subnet with a public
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
   `https://app.example.com/oauth2/callback` as an authorised redirect URI. The rest of the
   Google side (APIs, consent screen, scopes, Marketplace SDK) is in
   [`docs/GOOGLE-SETUP.md`](../../docs/GOOGLE-SETUP.md).
4. **The app secret**, which holds the Google client and the key that encrypts every stored refresh
   token. No secret value goes on a command line, so none lands in your shell history:
   ```sh
   SECRET_FILE="$(mktemp)" && chmod 600 "$SECRET_FILE"
   # The key is generated straight into the file; only the literal "$(openssl ...)" is in history.
   printf '{"GOOGLE_CLIENT_ID":"PASTE","GOOGLE_CLIENT_SECRET":"PASTE","LR_TOKEN_KEY":"%s","GA4_MEASUREMENT_ID":"","GA4_API_SECRET":""}\n' \
     "$(openssl rand -base64 32)" > "$SECRET_FILE"
   "${EDITOR:-nano}" "$SECRET_FILE"   # replace both PASTE values with the OAuth client's
   aws --profile P --region eu-west-1 secretsmanager create-secret --name licence-reclamation/app \
     --tags Key=project,Value=licence-reclamation --secret-string "file://$SECRET_FILE"
   ```
   1. Before deleting the file, copy the `LR_TOKEN_KEY` value from the editor into your password
      manager, so a copy exists **outside AWS**. Don't `echo` or `cat` it into the terminal.
   2. Then delete the file: `rm "$SECRET_FILE"`.

   The two GA4 keys must exist, even empty (analytics stays off), or the task cannot start: the
   template reads both from the secret (`infra/lightsail/README.md`, "Funnel analytics").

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

- **Uncommitted changes are refused.** Commit first. `ALLOW_DIRTY=1` overrides this for a
  throwaway test only: the image is tagged `-dirty-`, and ECR keeps just the 3 newest of those,
  so a dirty image left live can be deleted from under the service.
- **Database deletion protection is off during the very first create**, and nothing else is.
  If that create fails, its rollback can then delete the new, empty database. Once the service
  is stable, the script updates the stack again to turn protection on. If it stops before that
  (it says so), run it again. Every later `deploy.sh` and every release passes it as on.
  To check: `aws --profile P --region eu-west-1 rds describe-db-instances --query 'DBInstances[].[DBInstanceIdentifier,DeletionProtection]'`.

Then:
1. Point `DOMAIN_NAME` at the load balancer name it prints (a CNAME, or a Route 53 alias).
2. Confirm the alarm subscription email AWS sends to `ALARM_EMAIL`.
3. Check `https://app.example.com/actuator/health/liveness` answers `{"status":"UP"}`, then connect a
   test domain.

**Rolling back:** see Releasing below. A deploy whose task never becomes healthy is rolled back
automatically (ECS deployment circuit breaker).

**Logs:** `aws --profile P --region eu-west-1 logs tail /licence-reclamation/app --follow`

### A failed first deploy

When the very first create fails, CloudFormation rolls it back, and `deploy.sh` refuses to run
again until the stack is gone. Read the cause first:
`aws --profile P --region eu-west-1 cloudformation describe-stack-events --stack-name licence-reclamation --max-items 30`.

**`ROLLBACK_COMPLETE`** (the usual case): nothing is left running.
1. Delete the empty stack:
   ```sh
   aws --profile P --region eu-west-1 cloudformation delete-stack --stack-name licence-reclamation
   aws --profile P --region eu-west-1 cloudformation wait stack-delete-complete --stack-name licence-reclamation
   ```
2. If the database got as far as being created, the rollback left a final snapshot of it
   (empty). Delete it: list with
   `aws --profile P --region eu-west-1 rds describe-db-snapshots --snapshot-type manual --query 'DBSnapshots[].[DBSnapshotIdentifier,SnapshotCreateTime]'`,
   then `aws ... rds delete-db-snapshot --db-snapshot-identifier <id>`.
3. Fix the cause and run `deploy.sh` again.

**`ROLLBACK_FAILED` or `DELETE_FAILED`** (a stack created before deletion protection was a
parameter, or one where protection was switched on by hand): the database could not be deleted.
1. Find it and turn its protection off:
   ```sh
   DB_ID="$(aws --profile P --region eu-west-1 cloudformation describe-stack-resource --stack-name licence-reclamation \
     --logical-resource-id Database --query StackResourceDetail.PhysicalResourceId --output text)"
   aws --profile P --region eu-west-1 rds modify-db-instance --db-instance-identifier "$DB_ID" \
     --no-deletion-protection --apply-immediately
   ```
2. Delete the stack and wait, as in step 1 above. If it fails again, the events say which
   resource is holding it.
3. Delete the leftover snapshot (step 2 above), then run `deploy.sh` again.

**Only for a first create.** A failed *update* of a live stack ends in `UPDATE_ROLLBACK_COMPLETE`
(nothing to do; the old version runs) or `UPDATE_ROLLBACK_FAILED`. Never delete a live stack to
get out of that: fix what the events name, then run
`aws ... cloudformation continue-update-rollback --stack-name licence-reclamation`.

## Releasing (CI/CD)

Every push runs **CI** (`.github/workflows/ci.yml`): the backend check, the frontend build, lint
and tests, and the image build. To deploy what is on `master`:

```sh
git tag v0.3.0 && git push origin v0.3.0
gh run watch "$(gh run list --workflow Deploy --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```

The **Deploy** workflow runs CI again on the tag, pushes the image (tagged with the commit), and
updates the stack as the CloudFormation execution role. The stack gets **that tag's whole
`template.yaml`**, with its image as `ImageUri` and database deletion protection on; every
other parameter keeps its value. It waits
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

All but the ERROR-lines alarm also email an all-clear when they recover, so an incident's end
is in the inbox too. ERROR lines are mostly one-offs, and an all-clear for each would double
the mail.

For an outside view as well, point a free uptime monitor at `/actuator/health/liveness`.

## Restoring the database

RDS keeps 7 days of automated backups, so the database can go back to any second in that window
(point-in-time), or to a manual snapshot. A restore always makes a **new** instance. The stack
moves the app to it through the `DatabaseSnapshotIdentifier` parameter (`DB_SNAPSHOT_ID` in
`deploy.sh`): CloudFormation creates the instance from that snapshot, points `DB_URL` at it,
and rolls the task. Everything written after the restore point is lost.

1. **Point in time only: turn the moment into a snapshot.** Skip this step when restoring a
   snapshot you already have (a final snapshot, say). Times are UTC, and no later than
   `LatestRestorableTime` from `rds describe-db-instances`.
   ```sh
   out() { aws --profile P --region eu-west-1 cloudformation describe-stacks --stack-name licence-reclamation \
     --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text; }
   RDS=(aws --profile P --region eu-west-1 rds)
   "${RDS[@]}" restore-db-instance-to-point-in-time --source-db-instance-identifier "$(out DatabaseInstanceId)" \
     --target-db-instance-identifier lr-restore-tmp --restore-time 2026-10-01T09:00:00Z \
     --db-instance-class db.t4g.micro --db-subnet-group-name "$(out DatabaseSubnetGroupName)" \
     --no-publicly-accessible --no-multi-az --tags Key=project,Value=licence-reclamation
   "${RDS[@]}" wait db-instance-available --db-instance-identifier lr-restore-tmp
   "${RDS[@]}" create-db-snapshot --db-instance-identifier lr-restore-tmp --db-snapshot-identifier lr-restore-20261001-0900
   "${RDS[@]}" wait db-snapshot-available --db-snapshot-identifier lr-restore-20261001-0900
   "${RDS[@]}" delete-db-instance --db-instance-identifier lr-restore-tmp --skip-final-snapshot --delete-automated-backups
   ```
2. **Rebuild from the snapshot.** From a clean checkout of the release that is live now, with
   the same settings as the first deploy:
   ```sh
   DB_SNAPSHOT_ID=lr-restore-20261001-0900 DOMAIN_NAME=... CERTIFICATE_ARN=... ALARM_EMAIL=... ./infra/aws/deploy.sh P
   ```
   The old instance is replaced. It has deletion protection, so CloudFormation's cleanup cannot
   delete it: expect a `DELETE_FAILED` event for it, while the update itself completes. That
   leaves it for you to delete once the app runs on the restored data (step 4).
3. **Check:** `/actuator/health/liveness` is UP, the dashboard of a known domain shows the
   expected scans, and the log has no Flyway or connection errors.
4. **Clean up within 7 days** (see "Snapshots outlive backups" below): delete the old instance
   (`rds modify-db-instance --no-deletion-protection --apply-immediately`, then
   `rds delete-db-instance --skip-final-snapshot`), and the snapshot from step 1.
   Deleting the snapshot the stack was restored from *should* be safe, since CloudFormation does
   not read it again while the parameter is unchanged. **That is untried:** run a release
   afterwards and check it succeeds.
5. **Redo deletions made after the restore point.** A domain that disconnected or was erased
   between the restore point and now is back in the database. Erase it again before anything
   else runs against it; the privacy policy's restore promise depends on this.

**Keep the parameter.** The stack remembers `DatabaseSnapshotIdentifier`, and `deploy.sh`
without `DB_SNAPSHOT_ID`, like every release, leaves it as it is. Clearing it would replace the
database with an empty one.

**Same stack only.** The restored database keeps the master password it had, which matches this
stack's `DatabaseSecret`. A new stack (after the old one was deleted) generates a new password,
so the app cannot log in until the instance's master password is set to it
(`rds modify-db-instance --master-user-password`, from that stack's secret). Stored refresh
tokens also need the `LR_TOKEN_KEY` that encrypted them (or it in `LR_RETIRED_TOKEN_KEYS`).

### Snapshots outlive backups

Automated backups expire after 7 days. **Manual snapshots never do.** RDS keeps them until
someone deletes them. These are all manual:
- the final snapshot CloudFormation takes when the stack is deleted (`DeletionPolicy: Snapshot`);
- the one it takes when the instance is replaced, by a restore or a property change
  (`UpdateReplacePolicy: Snapshot`);
- any snapshot made for a restore (step 1 above).

The privacy policy promises that backups are gone within **7 days**. So delete each manual
snapshot within 7 days of it being taken, or as soon as it's not needed:
```sh
aws --profile P --region eu-west-1 rds describe-db-snapshots --snapshot-type manual \
  --query 'DBSnapshots[].[DBSnapshotIdentifier,SnapshotCreateTime]' --output table
aws --profile P --region eu-west-1 rds delete-db-snapshot --db-snapshot-identifier <id>
```

## Deliberate limits

- **One task.** The scheduled sweeps (monitoring, retention, the stale-job reaper, and the agent's routine and send sweeps)
  have no cross-instance lock. Two tasks would mostly be safe, but that is untested. `DesiredCount`
  stays at 1 until ShedLock or similar is added. A deploy briefly runs two tasks; that is fine.
- **Single-AZ database.** A zone outage means downtime, not data loss (backups and a final snapshot).
  `MultiAZ: true` doubles the database cost.
- **Deletion protection is on** (from the end of the first create), and deleting the stack
  snapshots the database first. To really delete it, turn protection off on the instance, then
  delete the stack, then delete that final snapshot within 7 days ("Snapshots outlive backups").
- **A deploy interrupts running scans after a 60-second grace** (`scan.shutdown-grace`). They are marked abandoned at
  once, so the admin's next visit starts a fresh scan (`ScanOrchestrator.failUnfinishedScansOnShutdown`).

## Contact form

`/contact` (the Impressum's second contact channel instead of a phone number) forwards each message
by email via SES and stores nothing. It is **off** until `ContactForwardTo` is set. To switch it on:

1. **Verify the sending domain in SES, in `eu-west-1`** (once). Messages go from
   `contact@<DomainName>`. The hosted zone for `workspaceradar.com` already exists in Route 53, so
   Easy DKIM's three CNAME records can go straight into it:
   ```sh
   aws sesv2 create-email-identity --region eu-west-1 --email-identity workspaceradar.com \
     --query 'DkimAttributes.Tokens' --output text
   # for each token T, add a CNAME  T._domainkey.workspaceradar.com -> T.dkim.amazonses.com
   aws sesv2 get-email-identity --region eu-west-1 --email-identity workspaceradar.com \
     --query VerifiedForSendingStatus    # true once DNS has propagated
   ```
   **Done 2026-10-31** for `workspaceradar.com` (verified; the change batch is
   `infra/lightsail/ses-dkim-workspaceradar.json`).
2. **The recipient.** The account's SES was in the **sandbox** until 2026-10-31 (checked
   2026-10-05), which can only send *to* verified addresses; AWS granted production access on
   2026-10-31 (50,000 emails a day), so any mailbox can receive the form now. The forwarding
   mailbox is also a verified identity in `eu-west-1`. The app caps the form at 50 a day and 5
   per address an hour.
3. **Deploy** with `CONTACT_FORWARD_TO=<mailbox> ./deploy.sh <profile>`. The parameter is `NoEcho`,
   and the stack keeps it, so releases leave it on. The task role gets `ses:SendEmail` on the
   domain and that address only.
4. **Check:** send a message through `https://<DomainName>/contact` and confirm it arrives with
   Reply-To set to the address you entered.

The mailbox is a privacy-policy matter as well as a setting: see `docs/legal/README.md`, "The contact
form".

## Turning on AI insights or the agent later

Both are off in this template (`AI_ENABLED`, `AGENT_ENABLED`), and the task role is empty until
then. (On the live Lightsail instance the agent and its actions are on since 2026-10-31; AI is
off.) To turn them on,
add to `TaskRole` in `template.yaml`:
- **AI:** `bedrock-mantle:CreateInference` on `anthropic.claude-opus-5` in `eu-west-1`, then the
  zero-retention call and `AI_ENABLED=true` in the container's `Environment`, as the main README's
  "Deploying AI insights" says.
- **The agent's emails:** `ses:SendEmail` on the verified sender identity (SES out of the sandbox,
  or customers' admins receive nothing). Then set `AGENT_ENABLED`, `AGENT_FROM`, `AGENT_NAME` and
  `AGENT_LINK_KEY` (`APP_BASE_URL=https://<domain>` is already in the container's `Environment`).
  Put the link key in the app secret, not the environment. Keep `AGENT_ACTIONS_ENABLED` false until the
  consent-screen scope is in place: step 2 (approved actions) is built. The main README's
  "Deploying the agent" has the full order, and its step 9 says what turning actions on requires.
