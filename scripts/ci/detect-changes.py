#!/usr/bin/env python3
"""Determine which lightweight CI jobs should run for a push, PR, or dispatch."""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request

SKIP_ANDROID_MARKERS = ("[skip android]", "[skip android-test]", "[skip tests]")

CI_META_FILES = {
    ".github/workflows/ci-checks.yml",
    "scripts/ci/detect-changes.py",
}

ANDROID_PREFIXES = (
    "app/src/main/java/",
    "app/src/main/kotlin/",
    "app/src/main/aidl/",
    "app/src/main/res/",
    "app/src/main/assets/web/",
    "app/src/main/assets/server-i18n/",
    "app/src/test/java/",
    "app/src/test/kotlin/",
    "stubs-bydauto/",
    "gradle/",
)

ANDROID_EXACT_FILES = {
    "app/src/main/AndroidManifest.xml",
    "app/build.gradle.kts",
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle.properties",
    "gradlew",
    "scripts/ci/run-targeted-unit-tests.sh",
}

MAX_COMPARE_FILES = 300
MAX_PR_PAGES = 5


def github_get_json(url: str, token: str) -> object:
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "overdrive-ci",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_changed_files() -> tuple[list[str], bool]:
    event = os.environ.get("GITHUB_EVENT_NAME", "").strip()
    repo = os.environ.get("GITHUB_REPOSITORY", "").strip()
    token = os.environ.get("GITHUB_TOKEN", "").strip()
    sha = os.environ.get("GITHUB_SHA", "").strip()
    before = os.environ.get("GITHUB_BEFORE", "").strip()
    pr_number = os.environ.get("PR_NUMBER", "").strip()

    if not repo:
        print("WARN: GITHUB_REPOSITORY missing; falling back to running all checks", file=sys.stderr)
        return [], True

    try:
        if event == "pull_request":
            if not pr_number:
                print("WARN: PR_NUMBER missing; falling back to running all checks", file=sys.stderr)
                return [], True
            files: list[str] = []
            for page in range(1, MAX_PR_PAGES + 1):
                url = f"https://api.github.com/repos/{repo}/pulls/{pr_number}/files?per_page=100&page={page}"
                data = github_get_json(url, token)
                if not isinstance(data, list):
                    print("WARN: Unexpected PR files payload; falling back to all checks", file=sys.stderr)
                    return [], True
                for item in data:
                    if isinstance(item, dict) and item.get("filename"):
                        files.append(str(item["filename"]))
                if len(files) >= MAX_COMPARE_FILES:
                    print("WARN: PR touches >=300 files; falling back to all checks", file=sys.stderr)
                    return [], True
                if len(data) < 100:
                    break
            return files, False

        if event == "push":
            if not sha:
                print("WARN: GITHUB_SHA missing; falling back to running all checks", file=sys.stderr)
                return [], True
            if not before or before == "0" * 40:
                url = f"https://api.github.com/repos/{repo}/commits/{sha}"
            else:
                url = f"https://api.github.com/repos/{repo}/compare/{before}...{sha}"
            data = github_get_json(url, token)
            if not isinstance(data, dict):
                print("WARN: Unexpected push diff payload; falling back to all checks", file=sys.stderr)
                return [], True
            raw_files = data.get("files") or []
            if len(raw_files) >= MAX_COMPARE_FILES:
                print("WARN: Push compare hit >=300 files cap; falling back to all checks", file=sys.stderr)
                return [], True
            files = [str(item["filename"]) for item in raw_files if isinstance(item, dict) and item.get("filename")]
            return files, False

        print(f"WARN: Unhandled event '{event}'; falling back to running all checks", file=sys.stderr)
        return [], True
    except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError, ValueError) as exc:
        print(f"WARN: Failed to fetch changed files ({exc}); falling back to all checks", file=sys.stderr)
        return [], True


def classify(files: list[str], fallback_all: bool, skip_android: bool) -> dict[str, bool]:
    if fallback_all:
        return {
            "android": not skip_android,
            "web": True,
            "worker": True,
            "fnos": True,
        }

    android = False
    web = False
    worker = False
    fnos = False

    for path in files:
        if path in CI_META_FILES:
            android = not skip_android
            web = True
            worker = True
            fnos = True
            continue
        if path.startswith("edge-worker/") or path == "scripts/ci/run-edge-worker-checks.sh":
            worker = True
        if path.startswith("fnos-app/"):
            fnos = True
        if (
            path.startswith("app/src/main/assets/web/")
            or path.startswith("app/src/test/js/")
            or path == "scripts/ci/run-web-js-checks.sh"
        ):
            web = True
        if not skip_android and (
            path in ANDROID_EXACT_FILES or any(path.startswith(prefix) for prefix in ANDROID_PREFIXES)
        ):
            android = True

    return {
        "android": android,
        "web": web,
        "worker": worker,
        "fnos": fnos,
    }


def write_outputs(outputs: dict[str, bool]) -> None:
    output_path = os.environ.get("GITHUB_OUTPUT", "").strip()
    if output_path:
        with open(output_path, "a", encoding="utf-8") as fh:
            for key, val in outputs.items():
                fh.write(f"{key}={'true' if val else 'false'}\n")
    summary = " ".join(f"{k}={'true' if v else 'false'}" for k, v in outputs.items())
    print(f"Detected CI jobs: {summary}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Detect lightweight CI check scopes.")
    parser.add_argument("--files-stdin", action="store_true", help="Read changed file paths from stdin.")
    args = parser.parse_args()

    event = os.environ.get("GITHUB_EVENT_NAME", "").strip()

    if not args.files_stdin and event == "workflow_dispatch":
        outputs = {
            "android": os.environ.get("INPUT_RUN_ANDROID_TESTS", "true").strip().lower() == "true",
            "web": os.environ.get("INPUT_RUN_WEB_CHECKS", "true").strip().lower() == "true",
            "worker": os.environ.get("INPUT_RUN_WORKER_TESTS", "true").strip().lower() == "true",
            "fnos": os.environ.get("INPUT_RUN_FNOS_TESTS", "true").strip().lower() == "true",
        }
        write_outputs(outputs)
        return 0

    head_msg = os.environ.get("HEAD_COMMIT_MSG", "")
    skip_android = False
    if args.files_stdin or event == "push":
        lowered = head_msg.lower()
        for marker in SKIP_ANDROID_MARKERS:
            if marker in lowered:
                skip_android = True
                print(f"INFO: Found {marker} in commit message; skipping android-unit-tests", file=sys.stderr)
                break

    if args.files_stdin:
        files = [line.strip() for line in sys.stdin if line.strip()]
        fallback_all = False
    else:
        files, fallback_all = fetch_changed_files()

    outputs = classify(files, fallback_all=fallback_all, skip_android=skip_android)
    write_outputs(outputs)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
