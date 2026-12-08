#!/usr/bin/env python3
"""Verify a signed release candidate and emit its update metadata."""

import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path

PACKAGES = {
    "original": "com.zhiliaoapp.musically",
    "asia": "com.ss.android.ugc.trill",
}


def badging(aapt, apk):
    output = subprocess.check_output([aapt, "dump", "badging", apk], text=True, encoding="utf-8")
    package = next(line for line in output.splitlines() if line.startswith("package: "))
    fields = dict(re.findall(r"(\w+)='([^']*)'", package))
    if "split" in fields:
        raise ValueError(f"{apk} is a split APK")
    return fields, output


def verify(args):
    log = args.patch_log.read_text(encoding="utf-8", errors="replace")
    for patch in ("Settings", "TikTok updater"):
        if not re.search(rf'(?m)\bINFO: "{patch}" succeeded\s*$', log):
            raise ValueError(f"ReVanced CLI did not report that the required {patch} patch succeeded")

    stock, _ = badging(args.aapt, args.base)
    apk, output = badging(args.aapt, args.apk)
    for fields in (stock, apk):
        if fields["name"] != PACKAGES[args.variant]:
            raise ValueError(f"Unexpected package for {args.variant}: {fields['name']}")
    if apk["versionName"] != stock["versionName"]:
        raise ValueError(f"Patched APK changed versionName: {stock['versionName']} -> {apk['versionName']}")

    upstream_version_code = int(stock["versionCode"])
    version_code = int(apk["versionCode"])
    expected_version_code = upstream_version_code if args.version_code is None else args.version_code
    if version_code != expected_version_code or version_code < upstream_version_code:
        raise ValueError(f"Unexpected APK versionCode {version_code}; expected {expected_version_code}")
    min_sdk = re.search(r"(?m)^sdkVersion:'(\d+)'$", output)
    native_code = re.search(r"(?m)^native-code:(.*)$", output)
    abis = re.findall(r"'([^']+)'", native_code[1]) if native_code else []
    if not min_sdk or version_code <= 0 or "arm64-v8a" not in abis:
        raise ValueError("Candidate must have a valid SDK and versionCode and contain arm64-v8a")

    if "uses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'" not in output:
        raise ValueError("Patched APK lacks permission to request an update installation")
    manifest = subprocess.check_output(
        [args.aapt, "dump", "xmltree", args.apk, "AndroidManifest.xml"], text=True, encoding="utf-8"
    )
    if '"app.revanced.extension.tiktok.update.UpdateInstaller"' not in manifest:
        raise ValueError("Patched APK lacks the update installer status receiver")

    signature = subprocess.check_output(
        [args.apksigner, "verify", "--print-certs", args.apk], text=True
    )
    # Build Tools 37 prefixes the signer with its APK signature-scheme version.
    certs = re.findall(
        r"(?m)^(?:Signer #\d+|V\d+(?:\.\d+)? Signer(?: #\d+)?:)"
        r"[ \t]+certificate SHA-256 digest:[ \t]+([a-fA-F0-9]{64})[ \t]*$",
        signature,
    )
    if len(certs) != 1:
        raise ValueError("Expected exactly one verified APK signing certificate")

    with args.apk.open("rb") as file:
        checksum = hashlib.file_digest(file, "sha256").hexdigest()

    release_url = f"{args.repository_url}/releases/tag/{args.tag}"
    return {
        "schemaVersion": 1,
        "variant": args.variant,
        "packageName": apk["name"],
        "versionCode": version_code,
        "upstreamVersionCode": upstream_version_code,
        "upstreamVersionName": stock["versionName"],
        "buildId": args.tag,
        "buildSequence": args.run_number,
        "minSdk": int(min_sdk[1]),
        "abis": abis,
        "size": args.apk.stat().st_size,
        "sha256": checksum,
        "signerSha256": certs[0].lower(),
        "apkUrl": f"{args.repository_url}/releases/download/{args.tag}/{args.apk.name}",
        "releaseUrl": release_url,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--variant", choices=PACKAGES, required=True)
    for name in ("base", "apk", "patch-log", "output"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    for name in ("aapt", "apksigner", "repository-url", "tag"):
        parser.add_argument(f"--{name}", required=True)
    parser.add_argument("--run-number", type=int, required=True)
    parser.add_argument("--version-code", type=int)
    args = parser.parse_args()

    try:
        metadata = verify(args)
        args.output.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    except (KeyError, OSError, StopIteration, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"APK compatibility check failed: {error}\n")


if __name__ == "__main__":
    main()
