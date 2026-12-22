#!/usr/bin/env python3
"""Resolve and validate OverDrive APK version metadata for release/build workflows."""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import subprocess
import sys


def parse_gradle_defaults(gradle_path: pathlib.Path) -> tuple[str, str]:
    text = gradle_path.read_text(encoding="utf-8")
    ver_match = re.search(r'versionName\s*=\s*.*\?:\s*"([^"]+)"', text)
    code_match = re.search(r'versionCode\s*=\s*.*\?:\s*(\d+)', text)
    if not ver_match or not code_match:
        raise ValueError(f"Failed to parse default versionName/versionCode from {gradle_path}")
    return ver_match.group(1), code_match.group(1)


def derive_version_code(version: str) -> str | None:
    match = re.match(r"^(\d+)\.(\d)\.(\d{1,2})$", version)
    if not match:
        return None
    major = int(match.group(1), 10)
    minor = int(match.group(2), 10)
    patch = int(match.group(3), 10)
    return str(major * 1000 + minor * 100 + patch)


BRAVEHEART_TAG_RE = re.compile(r"braveheart-v(\d+\.\d+\.\d+)(?:\s*\((\d+)\))?")


def parse_braveheart_tag_version(ref_name: str = "braveheart") -> tuple[str | None, str | None]:
    def read_annotated_subject() -> str:
        res = subprocess.run(
            ["git", "for-each-ref", "--format=%(objecttype)\t%(contents:subject)", f"refs/tags/{ref_name}"],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode != 0:
            return ""
        raw = res.stdout.strip()
        if not raw:
            return ""
        parts = raw.split("\t", 1)
        obj_type = parts[0].strip()
        cand = parts[1].strip() if len(parts) > 1 else ""
        if obj_type == "tag" and BRAVEHEART_TAG_RE.search(cand):
            return cand
        print(
            f"INFO: ignoring refs/tags/{ref_name} local ref (objecttype='{obj_type}', subject='{cand}')",
            file=sys.stderr,
        )
        return ""

    subject = read_annotated_subject()
    if not subject and os.environ.get("GITHUB_ACTIONS") == "true":
        subprocess.run(
            [
                "git", "fetch", "--no-tags", "--force", "--depth=1", "origin",
                f"+refs/tags/{ref_name}:refs/tags/{ref_name}",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        subject = read_annotated_subject()

    if not subject:
        repo = os.environ.get("GITHUB_REPOSITORY", "").strip()
        if repo:
            try:
                import json
                import urllib.request

                headers = {"Accept": "application/vnd.github+json", "User-Agent": "overdrive-ci"}
                tok = os.environ.get("GITHUB_TOKEN", "").strip()
                if tok:
                    headers["Authorization"] = f"token {tok}"
                req = urllib.request.Request(
                    f"https://api.github.com/repos/{repo}/git/ref/tags/{ref_name}",
                    headers=headers,
                )
                with urllib.request.urlopen(req, timeout=15) as resp:
                    obj = json.loads(resp.read().decode("utf-8")).get("object") or {}
                if obj.get("type") == "tag" and obj.get("url"):
                    treq = urllib.request.Request(obj["url"], headers=headers)
                    with urllib.request.urlopen(treq, timeout=15) as tresp:
                        msg = json.loads(tresp.read().decode("utf-8")).get("message") or ""
                    subject = msg.splitlines()[0].strip() if msg else ""
            except Exception as exc:
                print(f"WARN: Failed to read tag message from GitHub API: {exc}", file=sys.stderr)

    print(f"INFO: braveheart tag subject='{subject}'", file=sys.stderr)
    match = BRAVEHEART_TAG_RE.search(subject)
    if not match:
        return None, None
    return match.group(1), match.group(2)


def write_env(values: dict[str, str]) -> None:
    env_path = os.environ.get("GITHUB_ENV", "").strip()
    if env_path:
        with open(env_path, "a", encoding="utf-8") as fh:
            for key, val in values.items():
                fh.write(f"{key}={val}\n")
    summary = " ".join(f"{k}={v}" for k, v in values.items())
    print(f"Resolved build metadata: {summary}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Resolve and validate APK build version.")
    parser.add_argument("--gradle-file", default="app/build.gradle.kts", help="Path to app/build.gradle.kts")
    args = parser.parse_args()

    default_version, default_version_code = parse_gradle_defaults(pathlib.Path(args.gradle_file))

    event = os.environ.get("GITHUB_EVENT_NAME", "").strip()
    ref = os.environ.get("GITHUB_REF", "").strip()
    ref_name = os.environ.get("GITHUB_REF_NAME", "").strip()
    input_channel = os.environ.get("INPUT_UPDATE_CHANNEL", "").strip()
    input_version = os.environ.get("INPUT_VERSION_NAME", "").strip()
    input_version_code = os.environ.get("INPUT_VERSION_CODE", "").strip()
    input_publish = os.environ.get("INPUT_PUBLISH_RELEASE", "").strip().lower()

    if event == "push" and ref == "refs/tags/braveheart":
        tag_version, tag_code = parse_braveheart_tag_version("braveheart")
        if not tag_version:
            print(
                "ERROR: Failed to resolve braveheart-vX.Y.Z from refs/tags/braveheart annotation; "
                "refusing to fall back silently to build.gradle.kts default version",
                file=sys.stderr,
            )
            return 1
        version = tag_version
        version_code = tag_code
        if not version_code:
            if version == default_version:
                version_code = default_version_code
            else:
                derived = derive_version_code(version)
                if derived is None:
                    print(
                        f"ERROR: braveheart tag version '{version}' requires explicit versionCode in tag message",
                        file=sys.stderr,
                    )
                    return 1
                version_code = derived
                print(
                    f"INFO: Auto-derived versionCode={version_code} from braveheart tag version={version}",
                    file=sys.stderr,
                )
        write_env(
            {
                "APP_VERSION": version,
                "APP_VERSION_CODE": version_code,
                "APP_CHANNEL": "braveheart",
                "SHOULD_PUBLISH": "true",
                "RELEASE_TAG": "braveheart",
            }
        )
        return 0

    if event == "push" and ref.startswith("refs/tags/v"):
        tag_version = ref_name
        if tag_version.startswith("v"):
            tag_version = tag_version[1:]
        if tag_version.endswith("-cn-sec"):
            tag_version = tag_version[: -len("-cn-sec")]
        if tag_version != default_version:
            print(
                f"ERROR: Tag {ref_name} expects versionName={tag_version}, "
                f"but {args.gradle_file} has {default_version}",
                file=sys.stderr,
            )
            return 1
        write_env(
            {
                "APP_VERSION": default_version,
                "APP_VERSION_CODE": default_version_code,
                "APP_CHANNEL": "alpha",
                "SHOULD_PUBLISH": "true",
                "RELEASE_TAG": ref_name,
            }
        )
        return 0

    if event == "workflow_dispatch":
        channel = input_channel or "alpha"
        if channel not in {"alpha", "braveheart"}:
            print(f"ERROR: Invalid update_channel '{channel}' (expected 'alpha' or 'braveheart')", file=sys.stderr)
            return 1

        publish = input_publish == "true"
        if publish and ref != "refs/heads/main":
            print(f"ERROR: publish_release=true requires main branch, got {ref}", file=sys.stderr)
            return 1

        version = input_version or default_version
        version_code = input_version_code
        if not version_code:
            if version == default_version:
                version_code = default_version_code
            else:
                derived = derive_version_code(version)
                if derived is None:
                    print(
                        f"ERROR: version_name overridden to '{version}' without version_code; "
                        "please specify version_code explicitly",
                        file=sys.stderr,
                    )
                    return 1
                version_code = derived
                print(f"INFO: Auto-derived versionCode={version_code} from versionName={version}", file=sys.stderr)

        if not version_code.isdigit() or int(version_code, 10) <= 0:
            print(f"ERROR: Invalid version_code '{version_code}' (must be a positive integer)", file=sys.stderr)
            return 1

        release_tag = "braveheart" if channel == "braveheart" else f"v{version}-cn-sec"
        write_env(
            {
                "APP_VERSION": version,
                "APP_VERSION_CODE": version_code,
                "APP_CHANNEL": channel,
                "SHOULD_PUBLISH": "true" if publish else "false",
                "RELEASE_TAG": release_tag,
            }
        )
        return 0

    print(f"ERROR: Unsupported event/ref combination: event='{event}', ref='{ref}'", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
