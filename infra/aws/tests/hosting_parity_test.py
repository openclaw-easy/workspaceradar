"""The two ways the app can be hosted must give it the same settings.

WorkspaceRadar runs on Lightsail (infra/lightsail/docker-compose.yml) since 2026-10-05, and the
ECS/RDS stack (infra/aws/template.yaml) is kept to move back to once paid usage needs it. A setting
added to one and forgotten in the other would surface only on migration day, as a broken scan or a
missing privacy guard. This fails the build first.

Checks:
  1. Both pass the app the same environment variable names (minus the documented exceptions).
  2. Both pass every setting application.yml reads (any ${NAME}, with or without a default), minus
     the documented exceptions. A default that happens to work today still can't be changed on the
     host otherwise: LR_TOKEN_KEY_ID and LR_RETIRED_TOKEN_KEYS never reached the container, so a key
     rotation made every stored token unreadable while health stayed green.
  3. Both database URLs keep logServerErrorDetail=false (no stored values in error messages).
  4. Lightsail gives the app at least 90 s to stop (a 20 s web drain plus 60 s for running scans);
     Docker's 10 s default stranded running scans for ~35 minutes. ECS has StopTimeout: 120.
  5. The checks can fail: a copy with a variable removed is reported.

Run: python3 infra/aws/tests/hosting_parity_test.py (needs PyYAML).
"""
import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]
COMPOSE = ROOT / "infra/lightsail/docker-compose.yml"
TEMPLATE = ROOT / "infra/aws/template.yaml"
APPLICATION_YML = ROOT / "backend/src/main/resources/application.yml"

# Settings only one host needs, each with the reason. Keep this list short and explained.
ONLY_LIGHTSAIL = {
    # Lightsail has no IAM role for the instance: SES credentials, once the contact form is on,
    # come from an access key in .env. On ECS the task role provides them.
    "AWS_ACCESS_KEY_ID",
    "AWS_SECRET_ACCESS_KEY",
}
ONLY_ECS: set = set()

# Settings application.yml reads that neither host passes, each with the reason. Empty today.
NOT_PASSED: set = set()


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


def compose_env(compose):
    return dict(compose["services"]["app"]["environment"])


def ecs_env(template):
    task = next(r for r in template["Resources"].values() if r["Type"] == "AWS::ECS::TaskDefinition")
    container = next(c for c in task["Properties"]["ContainerDefinitions"] if c["Name"] == "app")
    env = {e["Name"]: e["Value"] for e in container.get("Environment", [])}
    env.update({s["Name"]: "<secret>" for s in container.get("Secrets", [])})
    return env


def required_settings():
    """Every ${NAME} or ${NAME:default} in application.yml, comments aside."""
    text = "\n".join(line.split(" #")[0] for line in APPLICATION_YML.read_text().splitlines() if not line.lstrip().startswith("#"))
    return set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)(?::[^}]*)?\}", text)) - NOT_PASSED


def text_of(value):
    """The literal text of a value that may be a CloudFormation function like {"Sub": "..."}."""
    if isinstance(value, dict):
        return " ".join(text_of(v) for v in value.values())
    if isinstance(value, list):
        return " ".join(text_of(v) for v in value)
    return str(value)


def problems(lightsail, ecs, required):
    found = []
    for name in sorted(set(lightsail) - set(ecs) - ONLY_LIGHTSAIL):
        found.append(f"{name} is set on Lightsail but not in the ECS template")
    for name in sorted(set(ecs) - set(lightsail) - ONLY_ECS):
        found.append(f"{name} is set in the ECS template but not on Lightsail")
    for host, env in (("Lightsail", lightsail), ("ECS", ecs)):
        for name in sorted(required - set(env)):
            found.append(f"{host} doesn't pass {name}, which application.yml reads")
        if "logServerErrorDetail=false" not in text_of(env.get("DB_URL", "")):
            found.append(f"{host}'s DB_URL lacks logServerErrorDetail=false")
    return found


def main():
    lightsail = compose_env(yaml.safe_load(COMPOSE.read_text()))
    ecs = ecs_env(yaml.load(TEMPLATE.read_text(), Loader=CfnLoader))
    required = required_settings()

    # Guard the guard: the check must notice a setting missing from one side.
    broken = dict(lightsail)
    broken.pop("GOOGLE_REDIRECT_URI")
    assert problems(broken, ecs, required), "the parity check cannot fail"
    assert required >= {"DB_URL", "GOOGLE_REDIRECT_URI", "LR_TOKEN_KEY", "LR_TOKEN_KEY_ID", "LR_RETIRED_TOKEN_KEYS"}, f"settings misread: {required}"

    found = problems(lightsail, ecs, required)
    compose = yaml.safe_load(COMPOSE.read_text())
    grace = str(compose["services"]["app"].get("stop_grace_period", "10s"))
    seconds = int(grace[:-1]) * (60 if grace.endswith("m") else 1)
    if seconds < 90:
        found.append(f"Lightsail stop_grace_period is {grace}; the app needs at least 90s to stop cleanly")
    for p in found:
        print(f"not ok - {p}")
    if found:
        return 1
    print(f"ok   - Lightsail and ECS pass the app the same {len(set(lightsail) - ONLY_LIGHTSAIL)} settings")
    print(f"ok   - both pass all {len(required)} settings application.yml reads, and keep logServerErrorDetail=false")
    return 0


if __name__ == "__main__":
    sys.exit(main())
