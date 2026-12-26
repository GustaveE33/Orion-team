#!/usr/bin/env python3
"""Turn the shared MLD3D DLL pair in MaliBridge's latest APK into Orion's bundled VKD3D pack."""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile
from pathlib import Path

REPOSITORY = "ASEbrahim/MaliBridge"
API_LATEST = f"https://api.github.com/repos/{REPOSITORY}/releases/latest"
USER_AGENT = "Orion-Mld3d-Packager/1.0"
DEX_BUILD = re.compile(rb"MLD3D\s+([0-9a-f]{7,40})\s+\(vkd3d-proton", re.IGNORECASE)
SHA256 = re.compile(r"\b([0-9a-fA-F]{64})\b")
PE_ARM64 = 0xAA64


def request(url: str):
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": USER_AGENT,
            "Accept": "application/vnd.github+json",
        },
    )
    return urllib.request.urlopen(req, timeout=60)


def download(url: str, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    with request(url) as response, destination.open("wb") as out:
        shutil.copyfileobj(response, out, length=1024 * 1024)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def latest_release(work: Path) -> tuple[Path, str, str]:
    with request(API_LATEST) as response:
        release = json.load(response)

    tag = release.get("tag_name")
    if not isinstance(tag, str) or not tag:
        raise RuntimeError("GitHub's latest MaliBridge release did not provide a tag")

    assets = release.get("assets", [])
    apk_assets = [
        asset for asset in assets
        if asset.get("name", "").lower().endswith(".apk")
        and "malibridge" in asset.get("name", "").lower()
    ]
    if len(apk_assets) != 1:
        names = [asset.get("name") for asset in apk_assets]
        raise RuntimeError(f"Expected exactly one MaliBridge APK in {tag}; found {names}")
    apk_asset = apk_assets[0]
    sidecars = [asset for asset in assets if asset.get("name") == apk_asset["name"] + ".sha256"]
    if len(sidecars) != 1:
        raise RuntimeError(f"No unique SHA-256 sidecar for {apk_asset['name']} in {tag}")

    apk = work / apk_asset["name"]
    sidecar = work / sidecars[0]["name"]
    print(f"Fetching {REPOSITORY} {tag}: {apk_asset['name']}", flush=True)
    download(apk_asset["browser_download_url"], apk)
    download(sidecars[0]["browser_download_url"], sidecar)

    text = sidecar.read_text(errors="replace")
    match = SHA256.search(text)
    if not match:
        raise RuntimeError("MaliBridge's APK checksum sidecar did not contain a SHA-256 value")
    expected = match.group(1).lower()
    actual = sha256_file(apk)
    if actual != expected:
        raise RuntimeError(f"APK checksum mismatch: expected {expected}, got {actual}")
    print(f"Verified APK SHA-256: {actual}", flush=True)
    return apk, tag, actual


def local_release(apk: Path, tag: str, expected_sha: str) -> tuple[Path, str, str]:
    if not tag:
        raise ValueError("--release-tag is required when --apk is used")
    if not expected_sha or not re.fullmatch(r"[0-9a-fA-F]{64}", expected_sha):
        raise ValueError("--sha256 must be the 64-character expected APK SHA-256")
    actual = sha256_file(apk)
    if actual.lower() != expected_sha.lower():
        raise RuntimeError(f"APK checksum mismatch: expected {expected_sha.lower()}, got {actual}")
    return apk, tag, actual


def zstd_decompress(blob: bytes, description: str) -> bytes:
    try:
        result = subprocess.run(
            ["zstd", "-q", "-d", "-c"], input=blob, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, check=False,
        )
    except FileNotFoundError as exc:
        raise RuntimeError("zstd is required; install it before packaging MLD3D") from exc
    if result.returncode != 0:
        raise RuntimeError(f"Could not decompress {description}: {result.stderr.decode(errors='replace')}")
    return result.stdout


def validate_arm64_windows_dll(data: bytes, name: str) -> None:
    if len(data) < 128 or data[:2] != b"MZ":
        raise RuntimeError(f"{name} is not a valid PE DLL")
    pe_offset = struct.unpack_from("<I", data, 0x3C)[0]
    if pe_offset + 6 > len(data) or data[pe_offset:pe_offset + 4] != b"PE\0\0":
        raise RuntimeError(f"{name} has an invalid PE header")
    machine = struct.unpack_from("<H", data, pe_offset + 4)[0]
    if machine != PE_ARM64:
        raise RuntimeError(f"{name} is not an ARM64 Windows DLL (PE machine 0x{machine:04x})")


def locate_shared_build(apk: zipfile.ZipFile) -> tuple[str, str, str]:
    names = set(apk.namelist())
    build_ids: set[str] = set()
    dex_names = [name for name in names if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name)]
    for dex_name in dex_names:
        for match in DEX_BUILD.finditer(apk.read(dex_name)):
            build_ids.add(match.group(1).decode("ascii").lower())
    if len(build_ids) != 1:
        raise RuntimeError(f"Could not identify one shared MLD3D build in APK DEX metadata: {sorted(build_ids)}")

    build_id = next(iter(build_ids))
    dll_path = f"assets/mbhc/{build_id}/d3d12.dll.zst"
    if dll_path not in names:
        raise RuntimeError(f"Shared MLD3D d3d12.dll was not found at {dll_path}")

    # MaliBridge's shared release may hotfix only d3d12core.dll, keeping d3d12.dll
    # in the un-suffixed build directory. Prefer that matching -h1 core, then the
    # same directory. Fail on ambiguity rather than selecting a game-specific build.
    preferred_core = f"assets/mbhc/{build_id}-h1/d3d12core.dll.zst"
    exact_core = f"assets/mbhc/{build_id}/d3d12core.dll.zst"
    if preferred_core in names:
        core_path = preferred_core
    elif exact_core in names:
        core_path = exact_core
    else:
        matches = [
            name for name in names
            if name.startswith(f"assets/mbhc/{build_id}-") and name.endswith("/d3d12core.dll.zst")
        ]
        if len(matches) != 1:
            raise RuntimeError(f"Could not identify one shared d3d12core.dll for MLD3D build {build_id}: {matches}")
        core_path = matches[0]

    return build_id, dll_path, core_path


def make_archive(apk_path: Path, output: Path, release_tag: str, apk_sha: str) -> tuple[str, str]:
    try:
        apk = zipfile.ZipFile(apk_path)
    except zipfile.BadZipFile as exc:
        raise RuntimeError("Downloaded MaliBridge APK is not a valid ZIP/APK") from exc

    with apk:
        build_id, dll_asset, core_asset = locate_shared_build(apk)
        dll = zstd_decompress(apk.read(dll_asset), dll_asset)
        core = zstd_decompress(apk.read(core_asset), core_asset)
        validate_arm64_windows_dll(dll, "d3d12.dll")
        validate_arm64_windows_dll(core, "d3d12core.dll")

        output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="orion-mld3d-") as temp:
            tar_path = Path(temp) / "vkd3d-mld3d.tar"
            with tarfile.open(tar_path, "w", format=tarfile.USTAR_FORMAT) as tar:
                directory = tarfile.TarInfo("system32")
                directory.type = tarfile.DIRTYPE
                directory.mode = 0o755
                directory.mtime = 0
                tar.addfile(directory)
                for name, data in (("system32/d3d12.dll", dll), ("system32/d3d12core.dll", core)):
                    info = tarfile.TarInfo(name)
                    info.size = len(data)
                    info.mode = 0o644
                    info.mtime = 0
                    tar.addfile(info, io.BytesIO(data))
            subprocess.run(
                ["zstd", "-q", "-T0", "-19", "-f", str(tar_path), "-o", str(output)],
                check=True,
            )

    return build_id, sha256_file(output)


def copy_notices(apk_path: Path, assets_root: Path, release_tag: str, build_id: str, apk_sha: str) -> None:
    target = assets_root / "licenses" / "mld3d"
    target.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk_path) as apk:
        prefix = "assets/licenses/vkd3d-proton/"
        notices = [name for name in apk.namelist() if name.startswith(prefix) and not name.endswith("/")]
        if not notices:
            raise RuntimeError("MaliBridge APK contained no VKD3D-Proton license notices")
        for name in notices:
            relative = Path(name.removeprefix(prefix))
            out = target / "vkd3d-proton" / relative
            out.parent.mkdir(parents=True, exist_ok=True)
            out.write_bytes(apk.read(name))
    (target / "UPSTREAM.txt").write_text(
        "MLD3D binaries bundled by Orion from MaliBridge.\n"
        f"MaliBridge release: {release_tag}\n"
        f"MLD3D build: {build_id}\n"
        f"APK SHA-256: {apk_sha}\n"
        f"Source: https://github.com/{REPOSITORY}/releases/tag/{release_tag}\n"
        "The MaliBridge release identifies MLD3D as a vkd3d-proton build and says its MLD3D/Wine files are provided under GPL-2.0.\n"
        "See the accompanying upstream license/notice files. The release offers the MLD3D source on request: "
        f"https://github.com/{REPOSITORY}/issues\n",
        encoding="utf-8",
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("app/src/main/assets/dxwrapper/vkd3d-mld3d.tzst"))
    parser.add_argument("--assets-root", type=Path, default=Path("app/src/main/assets"))
    parser.add_argument("--apk", type=Path, help="Use a local APK instead of querying the latest release (for tests)")
    parser.add_argument("--sha256", help="Expected APK SHA-256; required with --apk")
    parser.add_argument("--release-tag", help="Release tag for a local APK")
    args = parser.parse_args()

    try:
        with tempfile.TemporaryDirectory(prefix="orion-mld3d-source-") as temp:
            if args.apk:
                apk_path, tag, apk_sha = local_release(args.apk, args.release_tag or "", args.sha256 or "")
            else:
                apk_path, tag, apk_sha = latest_release(Path(temp))
            build_id, pack_sha = make_archive(apk_path, args.output, tag, apk_sha)
            copy_notices(apk_path, args.assets_root, tag, build_id, apk_sha)

        summary = (
            f"Packaged MaliBridge {tag} MLD3D build {build_id}\n"
            f"Pack SHA-256: {pack_sha}\n"
            f"APK SHA-256: {apk_sha}\n"
            f"Output: {args.output}\n"
        )
        print(summary, end="", flush=True)
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            with open(summary_path, "a", encoding="utf-8") as stream:
                stream.write("## MLD3D package\n\n" + summary.replace("\n", "  \n") + "\n")
        output_path = os.environ.get("GITHUB_OUTPUT")
        if output_path:
            with open(output_path, "a", encoding="utf-8") as stream:
                stream.write(f"release_tag={tag}\nrelease_build={build_id}\npack_sha256={pack_sha}\n")
        return 0
    except Exception as exc:  # Fail the workflow closed if upstream changes layout or metadata.
        print(f"MLD3D packaging failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
