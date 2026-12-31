#!/usr/bin/env python3
"""Exact experimental exception; normal stable minimum still applies."""
from pathlib import Path
import os
import re

UP = "0.1.0-exp-a75ac468a5bf"
UP_SHA = "f3377ae899420df89815a68bd5febd8afcdb9c44ee3825d44e728d3f9254cbb1"
NET = "0.1.0-exp-0da0bf8b156e"
NET_SHA = "274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"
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
                       f'dev.n2k02:updater:{UP}@aar', f'dev.n2k02:networkcore:{NET}@aar',
                       'updaterAar.isTransitive = false', 'networkAar.isTransitive = false',
                       'dependsOn(verifyExperimentalUpdaterArtifacts)'):
            if marker not in source:
                raise ValueError(f"Missing exact approved experimental artifact gate: {marker}")
        if '"n2k02NetworkCore" to "networkcore"' not in settings:
            raise ValueError("Missing exact regular NetworkCore Maven repository")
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
