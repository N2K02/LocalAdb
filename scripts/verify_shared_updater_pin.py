#!/usr/bin/env python3
"""Exact experimental exception; normal stable minimum still applies."""
from pathlib import Path
import os
import re

UP = "0.1.0-exp-3de2e7f2c331"
UP_SHA = "e43e422e92539bf870eb2dd0bd4e2c20a121e082e5e4bb79f49e06c5e6b4451f"
NET = "0.1.0-exp-504f687a4a62"
NET_SHA = "298842d3409e41eabb88a9b21e39bf59fed641d81588f48f4f8a75f93d39d8ed"
PATTERN = re.compile(r'\b(?:implementation|api|compileOnly|runtimeOnly|\w+Implementation)\s*\(\s*["\']dev\.n2k02:updater:([^"\']+)["\']\s*\)')

def validate(source, settings, minimum=(0, 1, 19), stable=False):
    for marker in ('tasks.register("verifySharedUpdaterVersion")', 'dependsOn(verifySharedUpdaterVersion)'):
        if marker not in source:
            raise ValueError(f"Missing shared version gate: {marker}")
    versions = [m.group(1) for line in source.splitlines()
                if not line.lstrip().startswith("//") and (m := PATTERN.search(line))]
    if not versions:
        raise ValueError("Missing updater dependency")
    if UP in versions:
        if stable or versions != [UP]:
            raise ValueError("Exact experimental updater is not a stable or mixed dependency")
        for marker in (UP_SHA, NET_SHA, f'val networkCoreVersion = "{NET}"', 'configurationName.endsWith("RuntimeClasspath")',
                       'requested.version == networkCoreVersion', 'selected.version == networkCoreVersion',
                       'check(core.size == 1)',
                       f'dev.n2k02:updater:{UP}@aar', f'dev.n2k02:networkcore-updater:{NET}@aar',
                       'dependencySubstitution', 'selected.name == "networkcore-updater"',
                       'resolvedModules.none { it.group == "dev.n2k02" && it.name == "networkcore" }',
                       'updaterAar.isTransitive = false', 'networkAar.isTransitive = false',
                       'dependsOn(verifyExperimentalUpdaterArtifacts)'):
            if marker not in source:
                raise ValueError(f"Missing exact approved experimental artifact gate: {marker}")
        if '"n2k02NetworkCore" to "networkcore"' not in settings or 'includeModule("dev.n2k02", "networkcore-updater")' not in settings:
            raise ValueError("Missing scoped lightweight NetworkCore Maven repository")
        return versions
    for version in versions:
        if not re.fullmatch(r'\d+(?:\.\d+){2,}', version) or tuple(map(int, version.split('.'))) < minimum:
            raise ValueError(f"Invalid or outdated updater {version}; require stable {minimum} or exact reviewed experimental pin")
    return versions

if __name__ == "__main__":
    root = Path(__file__).resolve().parents[1]
    try:
        print("Verified updater pin:", validate((root/"app/build.gradle.kts").read_text(),
            (root/"settings.gradle.kts").read_text(), stable=os.environ.get("GITHUB_REF_NAME") == "main"))
    except ValueError as exc:
        raise SystemExit("::error::" + str(exc)) from exc
