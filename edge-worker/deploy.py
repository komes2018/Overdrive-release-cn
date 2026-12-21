#!/usr/bin/env python3
"""Idempotent Cloudflare Worker + D1 deployment script for overdrive-edge.

Reads credentials strictly from ~/.config/overdrive-cf/{cf.env,admin.env}.
Never prints or writes raw API tokens or admin tokens to logs or stdout.
"""

from __future__ import annotations

import json
import os
import re
import shlex
import urllib.error
import urllib.request
import uuid

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
WORKER_NAME = "overdrive-edge"
D1_DB_NAME = "overdrive-stats"
CUSTOM_HOSTNAME = "overdrive.komes2018.cloud"
GITHUB_REPO = "komes2018/Overdrive-release-cn"
COMPAT_DATE = "2026-12-01"


def load_env_file(path: str) -> dict[str, str]:
    if not os.path.isfile(path):
        raise SystemExit(f"Missing env file: {path}")
    values: dict[str, str] = {}
    with open(path, "r", encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, val = line.split("=", 1)
            key = key.strip()
            val = val.strip()
            try:
                parsed = shlex.split(val)
                val = parsed[0] if len(parsed) == 1 else val.strip("'\"")
            except ValueError:
                val = val.strip("'\"")
            values[key] = val
    return values


def cf_request(
    token: str,
    method: str,
    path: str,
    body: bytes | None = None,
    content_type: str = "application/json",
) -> tuple[int, dict]:
    url = "https://api.cloudflare.com/client/v4" + path
    headers = {
        "Authorization": f"Bearer {token}",
        "Content-Type": content_type,
    }
    req = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = {"success": False, "errors": [{"message": raw}]}
        return err.code, parsed


def ensure_d1_database(token: str, account_id: str) -> str:
    st, res = cf_request(token, "GET", f"/accounts/{account_id}/d1/database")
    if st != 200 or not res.get("success"):
        raise SystemExit(f"Failed to list D1 databases (HTTP {st}): {res.get('errors')}")

    for db in res.get("result") or []:
        if db.get("name") == D1_DB_NAME and db.get("uuid"):
            print(f"D1 database exists: {D1_DB_NAME} ({db['uuid']})")
            return db["uuid"]

    payload = json.dumps({
        "name": D1_DB_NAME,
        "primary_location_hint": "apac",
    }).encode("utf-8")
    st, created = cf_request(token, "POST", f"/accounts/{account_id}/d1/database", body=payload)
    if st not in (200, 201) or not created.get("success"):
        raise SystemExit(f"Failed to create D1 database (HTTP {st}): {created.get('errors')}")

    db_uuid = (created.get("result") or {}).get("uuid")
    if not db_uuid:
        raise SystemExit("Cloudflare D1 create response missing uuid")
    print(f"D1 database created: {D1_DB_NAME} ({db_uuid})")
    return db_uuid


def update_wrangler_toml(db_uuid: str) -> None:
    toml_path = os.path.join(SCRIPT_DIR, "wrangler.toml")
    with open(toml_path, "r", encoding="utf-8") as f:
        text = f.read()
    updated = re.sub(
        r'database_id\s*=\s*"[^"]*"',
        f'database_id = "{db_uuid}"',
        text,
        count=1,
    )
    if updated != text:
        with open(toml_path, "w", encoding="utf-8") as f:
            f.write(updated)
        print(f"Updated wrangler.toml database_id -> {db_uuid}")


def apply_schema(token: str, account_id: str, db_uuid: str) -> None:
    schema_path = os.path.join(SCRIPT_DIR, "schema.sql")
    with open(schema_path, "r", encoding="utf-8") as f:
        raw_sql = f.read()
    statements = [s.strip() for s in raw_sql.split(";") if s.strip()]
    for idx, stmt in enumerate(statements, start=1):
        payload = json.dumps({"sql": stmt + ";"}).encode("utf-8")
        st, res = cf_request(
            token,
            "POST",
            f"/accounts/{account_id}/d1/database/{db_uuid}/query",
            body=payload,
        )
        if st != 200 or not res.get("success"):
            raise SystemExit(f"Schema statement #{idx} failed (HTTP {st}): {res.get('errors')}")
    print(f"Applied D1 schema ({len(statements)} statements)")


def upload_worker(token: str, account_id: str, db_uuid: str) -> None:
    worker_path = os.path.join(SCRIPT_DIR, "src", "worker.js")
    with open(worker_path, "rb") as f:
        worker_bytes = f.read()

    metadata = {
        "main_module": "worker.js",
        "compatibility_date": COMPAT_DATE,
        "keep_bindings": ["secret_text"],
        "bindings": [
            {"type": "d1", "name": "DB", "id": db_uuid},
            {"type": "plain_text", "name": "GITHUB_REPO", "text": GITHUB_REPO},
            {"type": "plain_text", "name": "R2_PUBLIC_BASE_URL", "text": f"https://{CUSTOM_HOSTNAME}/dl"},
        ],
    }

    boundary = "----overdriveBoundary" + uuid.uuid4().hex
    parts: list[bytes] = []

    def add_part(name: str, content: bytes, content_type: str, filename: str | None = None) -> None:
        disp = f'form-data; name="{name}"'
        if filename:
            disp += f'; filename="{filename}"'
        header = (
            f"--{boundary}\r\n"
            f"Content-Disposition: {disp}\r\n"
            f"Content-Type: {content_type}\r\n\r\n"
        ).encode("utf-8")
        parts.append(header + content + b"\r\n")

    add_part("metadata", json.dumps(metadata).encode("utf-8"), "application/json")
    add_part("worker.js", worker_bytes, "application/javascript+module", filename="worker.js")
    parts.append(f"--{boundary}--\r\n".encode("utf-8"))
    body = b"".join(parts)

    st, res = cf_request(
        token,
        "PUT",
        f"/accounts/{account_id}/workers/scripts/{WORKER_NAME}",
        body=body,
        content_type=f"multipart/form-data; boundary={boundary}",
    )
    if st != 200 or not res.get("success"):
        raise SystemExit(f"Worker upload failed (HTTP {st}): {res.get('errors')}")
    print(f"Uploaded Worker script: {WORKER_NAME}")


def upload_worker_secret(token: str, account_id: str, secret_name: str, secret_value: str) -> None:
    payload = json.dumps({
        "name": secret_name,
        "text": secret_value,
        "type": "secret_text",
    }).encode("utf-8")
    st, res = cf_request(
        token,
        "PUT",
        f"/accounts/{account_id}/workers/scripts/{WORKER_NAME}/secrets",
        body=payload,
    )
    if st not in (200, 201) or not res.get("success"):
        raise SystemExit(f"Secret upload failed for {secret_name} (HTTP {st}): {res.get('errors')}")
    print(f"Bound Worker secret: {secret_name}")


def upload_admin_secret(token: str, account_id: str, admin_token: str) -> None:
    upload_worker_secret(token, account_id, "ADMIN_TOKEN", admin_token)


def bind_custom_domain(token: str, account_id: str, zone_id: str) -> None:
    payload = json.dumps({
        "environment": "production",
        "hostname": CUSTOM_HOSTNAME,
        "service": WORKER_NAME,
        "zone_id": zone_id,
    }).encode("utf-8")
    st, res = cf_request(
        token,
        "PUT",
        f"/accounts/{account_id}/workers/domains",
        body=payload,
    )
    if st not in (200, 201) or not res.get("success"):
        raise SystemExit(f"Custom domain bind failed (HTTP {st}): {res.get('errors')}")
    result = res.get("result") or {}
    print(f"Bound custom domain: {result.get('hostname', CUSTOM_HOSTNAME)} -> {WORKER_NAME}")


def main() -> None:
    cf_dir = os.path.expanduser("~/.config/overdrive-cf")
    cf_env = load_env_file(os.path.join(cf_dir, "cf.env"))
    admin_env = load_env_file(os.path.join(cf_dir, "admin.env"))

    api_token = cf_env.get("CLOUDFLARE_API_TOKEN", "").strip()
    account_id = cf_env.get("CLOUDFLARE_ACCOUNT_ID", "").strip()
    zone_id = cf_env.get("CLOUDFLARE_ZONE_ID", "").strip()
    admin_token = admin_env.get("ADMIN_TOKEN", "").strip()

    if not api_token or not account_id or not zone_id:
        raise SystemExit("Incomplete cf.env credentials")
    if not admin_token:
        raise SystemExit("Missing ADMIN_TOKEN in admin.env")

    db_uuid = ensure_d1_database(api_token, account_id)
    update_wrangler_toml(db_uuid)
    apply_schema(api_token, account_id, db_uuid)
    upload_worker(api_token, account_id, db_uuid)
    upload_admin_secret(api_token, account_id, admin_token)
    github_token = cf_env.get("GITHUB_TOKEN", "").strip()
    if github_token:
        upload_worker_secret(api_token, account_id, "GITHUB_TOKEN", github_token)
    bind_custom_domain(api_token, account_id, zone_id)


if __name__ == "__main__":
    main()
