#!/usr/bin/env bash
set -euo pipefail

# Validate a release git tag (vMAJOR.MINOR.PATCH[-(alpha|beta|rc).N]), verify that it
# matches core/Cargo.toml [workspace.package].version, compute a deterministic strictly
# monotonic Android versionCode (< 2100000000), and verify it exceeds all prior v*.*.* tags.
#
# Inputs:
#   RELEASE_TAG   Git tag name (e.g. v0.0.1-beta.1) or pass --tag <tag>
#   GITHUB_OUTPUT Optional GitHub Actions output file path
#
# Optional flags:
#   --tag <tag>           Override RELEASE_TAG
#   --cargo-toml <path>   Path to core/Cargo.toml (default: <repo-root>/core/Cargo.toml)
#   --repo-dir <path>     Git repository directory (default: parent of tools/)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFAULT_REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

exec python3 - "$DEFAULT_REPO_DIR" "$@" <<'PY'
import argparse
import os
import re
import subprocess
import sys
import tomllib

SEMVER_TAG_RE = re.compile(
    r"\Av(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)"
    r"(?:-(alpha|beta|rc)\.(0|[1-9][0-9]*))?\Z"
)

MAX_MAJOR = 209
MAX_MINOR = 99
MAX_PATCH = 99
MAX_PRERELEASE = 99
MAX_VERSION_CODE = 2_100_000_000

STAGE_BASES = {
    "alpha": 100,
    "beta": 200,
    "rc": 300,
}


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    sys.exit(1)


def parse_tag(tag: str) -> tuple[str, int]:
    match = SEMVER_TAG_RE.match(tag)
    if not match:
        fail(
            f"Invalid release tag '{tag}'. Expected SemVer format "
            "vMAJOR.MINOR.PATCH with optional -alpha.N, -beta.N, or -rc.N suffix."
        )

    major = int(match.group(1))
    minor = int(match.group(2))
    patch = int(match.group(3))
    stage = match.group(4)
    prerelease_num = int(match.group(5)) if match.group(5) is not None else None

    if major > MAX_MAJOR:
        fail(f"Major version {major} in tag '{tag}' exceeds maximum supported value {MAX_MAJOR}.")
    if minor > MAX_MINOR:
        fail(f"Minor version {minor} in tag '{tag}' exceeds maximum supported value {MAX_MINOR}.")
    if patch > MAX_PATCH:
        fail(f"Patch version {patch} in tag '{tag}' exceeds maximum supported value {MAX_PATCH}.")
    if prerelease_num is not None and prerelease_num > MAX_PRERELEASE:
        fail(
            f"Pre-release number {prerelease_num} in tag '{tag}' exceeds "
            f"maximum supported value {MAX_PRERELEASE}."
        )

    stage_offset = STAGE_BASES[stage] + prerelease_num if stage is not None else 999
    version_code = major * 10_000_000 + minor * 100_000 + patch * 1_000 + stage_offset

    if version_code <= 0 or version_code >= MAX_VERSION_CODE:
        fail(
            f"Computed versionCode {version_code} for tag '{tag}' is outside "
            f"valid Android range (1..{MAX_VERSION_CODE - 1})."
        )

    version_name = tag[1:]
    return version_name, version_code


def check_prior_tags(repo_dir: str, current_tag: str, current_code: int) -> None:
    proc = subprocess.run(
        ["git", "-C", repo_dir, "tag", "-l", "v*.*.*"],
        check=True,
        capture_output=True,
        text=True,
    )
    for raw_line in proc.stdout.splitlines():
        other_tag = raw_line.strip()
        if not other_tag or other_tag == current_tag:
            continue
        match = SEMVER_TAG_RE.match(other_tag)
        if not match:
            print(
                f"WARNING: Ignoring non-SemVer existing tag '{other_tag}' during monotonicity check.",
                file=sys.stderr,
            )
            continue
        _, other_code = parse_tag(other_tag)
        if current_code <= other_code:
            fail(
                f"Computed versionCode {current_code} for '{current_tag}' does not exceed "
                f"existing tag '{other_tag}' (versionCode {other_code})."
            )


def check_cargo_version(cargo_toml_path: str, release_tag: str, expected_version_name: str) -> None:
    if not os.path.isfile(cargo_toml_path):
        fail(f"Cargo manifest not found at '{cargo_toml_path}'.")
    with open(cargo_toml_path, "rb") as f:
        data = tomllib.load(f)
    cargo_version = data.get("workspace", {}).get("package", {}).get("version")
    if not isinstance(cargo_version, str) or not cargo_version.strip():
        fail(f"Missing [workspace.package].version in '{cargo_toml_path}'.")
    if cargo_version != expected_version_name:
        fail(
            f"Version mismatch: git tag '{release_tag}' derives versionName "
            f"'{expected_version_name}', but {cargo_toml_path} [workspace.package].version "
            f"is '{cargo_version}'."
        )


def main() -> None:
    default_repo_dir = sys.argv[1]
    parser = argparse.ArgumentParser(description="Validate release tag and derive Android version.")
    parser.add_argument("--tag", default=os.environ.get("RELEASE_TAG", ""))
    parser.add_argument("--repo-dir", default=default_repo_dir)
    parser.add_argument("--cargo-toml", default=None)
    args = parser.parse_args(sys.argv[2:])

    release_tag = args.tag
    if not release_tag:
        fail("RELEASE_TAG environment variable or --tag argument is required.")

    repo_dir = args.repo_dir
    cargo_toml = args.cargo_toml or os.path.join(repo_dir, "core", "Cargo.toml")

    version_name, version_code = parse_tag(release_tag)
    check_cargo_version(cargo_toml, release_tag, version_name)
    check_prior_tags(repo_dir, release_tag, version_code)

    print(f"VERSION_NAME={version_name}")
    print(f"VERSION_CODE={version_code}")

    github_output = os.environ.get("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a", encoding="utf-8") as out:
            out.write(f"version_name={version_name}\n")
            out.write(f"version_code={version_code}\n")


if __name__ == "__main__":
    main()
PY
