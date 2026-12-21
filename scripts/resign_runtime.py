#!/usr/bin/env python3
"""Download official runtime APKs and re-sign them with the fork keystore.

The APK payload and assets/runtime.json stay untouched; only the APK signature changes so the
module passes the host app's same-signer check.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import urllib.request

OFFICIAL_CATALOG = "https://github.com/FongMi/Release/releases/download/module/catalog.json"
ABIS = ("arm64-v8a", "armeabi-v7a")


def fetch(url, path):
    request = urllib.request.Request(url, headers={"User-Agent": "TV-Release-Resigner"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=120) as response, path.open("wb") as output:
                digest = hashlib.sha256()
                size = 0
                while True:
                    block = response.read(1024 * 1024)
                    if not block:
                        break
                    output.write(block)
                    digest.update(block)
                    size += len(block)
            return size, digest.hexdigest()
        except OSError:
            if attempt == 3:
                raise
            time.sleep(2)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--modules", nargs="+", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--apksigner", required=True)
    parser.add_argument("--keystore", type=Path, required=True)
    parser.add_argument("--alias", required=True)
    parser.add_argument("--catalog", default=OFFICIAL_CATALOG)
    args = parser.parse_args()
    store_pass = os.environ.get("STORE_PASSWORD", "")
    key_pass = os.environ.get("KEY_PASSWORD", "") or store_pass
    if not store_pass:
        raise SystemExit("STORE_PASSWORD is required")

    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="runtime-resign-") as tmp:
        tmp_dir = Path(tmp)
        catalog_path = tmp_dir / "catalog.json"
        fetch(args.catalog, catalog_path)
        catalog = json.loads(catalog_path.read_text(encoding="utf-8"))
        modules = {entry["id"]: entry for entry in catalog.get("modules", [])}
        for module in args.modules:
            entry = modules.get(module)
            if entry is None:
                raise SystemExit(f"Official catalog has no module: {module}")
            artifacts = {artifact["abi"]: artifact for artifact in entry.get("artifacts", [])}
            for abi in ABIS:
                artifact = artifacts.get(abi)
                if artifact is None:
                    raise SystemExit(f"{module}: official catalog has no {abi} artifact")
                source = tmp_dir / f"{module}-{abi}.apk"
                size, sha = fetch(artifact["url"], source)
                if size != artifact["size"] or sha != artifact["sha256"]:
                    raise SystemExit(f"{module}/{abi}: official APK checksum mismatch")
                target = args.output / f"runtime-{module}-{abi.replace('-', '_')}.apk"
                env = dict(os.environ)
                env["STORE_PASSWORD"] = store_pass
                env["KEY_PASSWORD"] = key_pass
                command = [
                    args.apksigner, "sign",
                    "--ks", str(args.keystore),
                    "--ks-key-alias", args.alias,
                    "--ks-pass", "env:STORE_PASSWORD",
                    "--key-pass", "env:KEY_PASSWORD",
                    "--v1-signing-enabled", "false",
                    "--v2-signing-enabled", "true",
                    "--v3-signing-enabled", "false",
                    "--v4-signing-enabled", "false",
                    "--out", str(target),
                    str(source),
                ]
                subprocess.run(command, check=True, env=env)
                print(f"signed {module} {abi} -> {target}")
        print(f"Re-signed {len(args.modules)} module(s) from official catalog")


if __name__ == "__main__":
    main()
