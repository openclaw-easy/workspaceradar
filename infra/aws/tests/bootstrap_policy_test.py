"""Static checks on the IAM in infra/aws/bootstrap.yaml and template.yaml.

The deploy role hands CloudFormation a template, and CloudFormation acts as the execution role.
So whatever IAM the execution role may create is what a release -- anyone who can push a v* tag
-- may create. These checks pin that it cannot become an IAM administrator (final review,
2026-09-30). Run: python3 infra/aws/tests/bootstrap_policy_test.py (needs PyYAML).
"""
import sys
from pathlib import Path

import yaml

HERE = Path(__file__).resolve().parent
APP_ROLE_PREFIX = "licence-reclamation-"
ESCALATING = {"iam:CreateRole", "iam:PutRolePolicy", "iam:AttachRolePolicy"}


class CfnLoader(yaml.SafeLoader):
    """Reads CloudFormation short-form tags (!Ref, !Sub, ...) as {"Fn": value}."""


def _tag(loader, suffix, node):
    if isinstance(node, yaml.ScalarNode):
        value = loader.construct_scalar(node)
    elif isinstance(node, yaml.SequenceNode):
        value = loader.construct_sequence(node, deep=True)
    else:
        value = loader.construct_mapping(node, deep=True)
    return {suffix: value}


CfnLoader.add_multi_constructor("!", _tag)


def load(name):
    return yaml.load((HERE.parent / name).read_text(), Loader=CfnLoader)


def resources(template, kind):
    return {k: v for k, v in template["Resources"].items() if v["Type"] == kind}


def statements(role):
    for policy in role["Properties"].get("Policies", []):
        yield from policy["PolicyDocument"]["Statement"]


def as_list(value):
    return value if isinstance(value, list) else [value]


failures = []


def check(ok, message):
    print(("ok   - " if ok else "FAIL - ") + message)
    if not ok:
        failures.append(message)


bootstrap = load("bootstrap.yaml")
app = load("template.yaml")

# 1. The bootstrap's own roles sit outside the prefix the execution role may manage, so no
#    release can rewrite the role it deploys as, or the execution role itself.
for name, role in resources(bootstrap, "AWS::IAM::Role").items():
    role_name = role["Properties"].get("RoleName")
    check(isinstance(role_name, str) and not role_name.startswith(APP_ROLE_PREFIX),
          f"bootstrap role {name} has a fixed name outside {APP_ROLE_PREFIX}* (got {role_name!r})")

# 2. Every statement letting the execution role create a role or give it permissions requires
#    the app permissions boundary, and attaching is limited to the ECS task execution policy.
execution = bootstrap["Resources"]["CloudFormationExecutionRole"]
for st in statements(execution):
    actions = set(as_list(st.get("Action", [])))
    if st.get("Effect") != "Allow" or not actions & ESCALATING:
        continue
    condition = st.get("Condition", {})
    check("iam:PermissionsBoundary" in condition.get("StringEquals", {}),
          f"{sorted(actions & ESCALATING)} requires iam:PermissionsBoundary")
    if "iam:AttachRolePolicy" in actions:
        arns = condition.get("ArnEquals", {}).get("iam:PolicyARN")
        check(arns is not None, "iam:AttachRolePolicy is limited by iam:PolicyARN")
check(any(set(as_list(st.get("Action", []))) & ESCALATING for st in statements(execution)),
      "guard the guard: the execution role's IAM statements were found")

# 3. The boundary denies IAM and STS outright.
boundaries = resources(bootstrap, "AWS::IAM::ManagedPolicy")
check(len(boundaries) == 1, "the bootstrap defines exactly one managed policy, the boundary")
for name, policy in boundaries.items():
    denied = {a for st in policy["Properties"]["PolicyDocument"]["Statement"]
              if st["Effect"] == "Deny" for a in as_list(st["Action"])}
    check({"iam:*", "sts:*"} <= denied, f"boundary {name} denies iam:* and sts:*")

# 4. The app stack's roles carry that boundary, or CloudFormation could not create them.
for name, role in resources(app, "AWS::IAM::Role").items():
    check("PermissionsBoundary" in role["Properties"], f"app role {name} carries the permissions boundary")

# 5. The image repository: a release tag always means the image it first meant, and builds from
#    a dirty tree cannot crowd release images out of the lifecycle window (a rollback reuses the
#    exact image only while it is still there).
import json

repo = bootstrap["Resources"]["ImageRepository"]["Properties"]
# The Lightsail grants (Deploy workflow, 2026-10-05): the only write, PutInstancePublicPorts, is pinned
# to the one instance's ARN, never *. The read (GetInstancePortStates) can only be granted on *.
deploy_role = resources(bootstrap, "AWS::IAM::Role")["GitHubDeployRole"]
lightsail_actions = {}
for st in statements(deploy_role):
    if isinstance(st, dict) and "If" in st:
        st = st["If"][1]
    if isinstance(st, dict):
        for a in as_list(st.get("Action", [])):
            if str(a).startswith("lightsail:"):
                lightsail_actions[a] = st.get("Resource")
check(set(lightsail_actions) == {"lightsail:PutInstancePublicPorts", "lightsail:GetInstancePortStates"},
      "the deploy role may only set one instance's firewall and read firewall rules")
check(lightsail_actions.get("lightsail:PutInstancePublicPorts") == {"Ref": "LightsailInstanceArn"},
      "the deploy role's only Lightsail write is limited to the instance passed in")
check(repo.get("ImageTagMutability") == "IMMUTABLE", "image tags are immutable")
rules = json.loads(repo["LifecyclePolicy"]["LifecyclePolicyText"])["rules"]
dirty_first = sorted(rules, key=lambda r: r["rulePriority"])[0]["selection"]
check(dirty_first.get("tagPatternList") == ["*-dirty-*"],
      "the first lifecycle rule expires dirty-tree builds on their own")

sys.exit(1 if failures else 0)
