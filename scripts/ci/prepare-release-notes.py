#!/usr/bin/env python3
"""Prepare GitHub Release title and markdown body from docs/releases/."""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import sys

SIGNING_FINGERPRINT = "adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293"
TITLE_COMMENT_RE = re.compile(r"^<!--\s*title:\s*(.+?)\s*-->$")


def substitute(text: str, version: str, version_code: str) -> str:
    return text.replace("{{VERSION}}", version).replace("{{VERSION_CODE}}", version_code)


def write_env(values: dict[str, str]) -> None:
    env_path = os.environ.get("GITHUB_ENV", "").strip()
    if env_path:
        with open(env_path, "a", encoding="utf-8") as fh:
            for key, val in values.items():
                clean = val.replace("\r", " ").replace("\n", " ").strip()
                fh.write(f"{key}={clean}\n")
    summary = " ".join(f"{k}={v}" for k, v in values.items())
    print(f"Prepared release notes: {summary}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Prepare GitHub Release title and body.")
    parser.add_argument("--body-out", default="/tmp/overdrive-release-body.md", help="Output path for release body.")
    args = parser.parse_args()

    version = os.environ.get("APP_VERSION", "").strip()
    version_code = os.environ.get("APP_VERSION_CODE", "").strip()
    channel = os.environ.get("APP_CHANNEL", "alpha").strip() or "alpha"
    input_title = os.environ.get("INPUT_RELEASE_TITLE", "").strip()
    input_notes_path = os.environ.get("INPUT_RELEASE_NOTES_PATH", "").strip()

    if not version or not version_code:
        print("ERROR: APP_VERSION and APP_VERSION_CODE must be set", file=sys.stderr)
        return 1

    if input_notes_path:
        notes_path = pathlib.Path(input_notes_path)
        if not notes_path.is_file():
            print(f"ERROR: Specified release_notes_path does not exist: {notes_path}", file=sys.stderr)
            return 1
    elif channel == "braveheart":
        notes_path = pathlib.Path("docs/releases/braveheart.md")
    else:
        notes_path = pathlib.Path(f"docs/releases/v{version}.md")

    file_title = ""
    if notes_path.is_file():
        content = notes_path.read_text(encoding="utf-8")
        lines = content.splitlines()
        if lines:
            match = TITLE_COMMENT_RE.match(lines[0].strip())
            if match:
                file_title = match.group(1).strip()
                lines = lines[1:]
                if lines and lines[0].strip() == "":
                    lines = lines[1:]
        body = "\n".join(lines).rstrip() + "\n"
        file_title = substitute(file_title, version, version_code)
        body = substitute(body, version, version_code)
        use_generate = "false"
        print(f"INFO: Loaded release notes from {notes_path}")
    else:
        body = (
            f"## OverDrive v{version}（`versionCode={version_code}` · `UPDATE_CHANNEL={channel}`）\n\n"
            f"> 未找到对应发布说明文件 `{notes_path}`，已启用自动生成的变更列表兜底。\n\n"
            "### 🔒 签名与升级说明\n"
            f"- 沿用永久独立车机密钥签名（SHA-256 指纹 `{SIGNING_FINGERPRINT}`），"
            "支持直接应用内无损覆盖升级。\n"
        )
        use_generate = "true"
        print(f"INFO: Notes file {notes_path} not found; using fallback body + generated release notes")

    if input_title:
        release_title = substitute(input_title, version, version_code)
    elif file_title:
        release_title = file_title
    elif channel == "braveheart":
        release_title = f"OverDrive 尝鲜版 braveheart-v{version}"
    else:
        release_title = f"OverDrive v{version}"

    out_path = pathlib.Path(args.body_out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(body, encoding="utf-8")

    write_env(
        {
            "RELEASE_TITLE": release_title,
            "RELEASE_BODY_PATH": str(out_path),
            "USE_GENERATE_RELEASE_NOTES": use_generate,
        }
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
