#!/usr/bin/env python3
"""Patch the stock KernelPatch LKM packages to trust the Mobius manager.

KernelPatch's prebuilt kernelpatch.ko files embed two trusted-manager entries.
The second one is a test package (com.example.apatch) of the same length as
me.starsovo.mobius. Replacing that entry's package string and certificate
digest lets the LKM authenticate the renamed manager without rebuilding every
KMI module. The patch is intentionally strict: each expected byte pattern must
occur exactly once.
"""
from __future__ import annotations

import argparse
import hashlib
import pathlib
import subprocess
import sys

OLD_PACKAGE = b"com.example.apatch\x00"
OLD_DIGEST = bytes.fromhex(
    "e51133125fef56aa528391fcc20494eb"
    "b538bd8e093d6c475d6d002a7a121a8f"
)


def cert_digest(keystore: str, alias: str, storepass: str) -> bytes:
    result = subprocess.run(
        [
            "keytool", "-exportcert", "-alias", alias,
            "-keystore", keystore, "-storepass", storepass,
        ],
        check=True,
        stdout=subprocess.PIPE,
    )
    return hashlib.sha256(result.stdout).digest()


def patch(path: pathlib.Path, package: str, digest: bytes) -> None:
    new_package = package.encode() + b"\x00"
    if len(new_package) > len(OLD_PACKAGE):
        raise ValueError(f"package too long for the reserved entry: {package}")
    padded = new_package + b"\x00" * (len(OLD_PACKAGE) - len(new_package))
    data = path.read_bytes()
    if data.count(padded) == 1 and data.count(digest) == 1:
        print(f"already patched {path}")
        return
    if data.count(OLD_PACKAGE) != 1 or data.count(OLD_DIGEST) != 1:
        raise ValueError(f"unexpected trust-table layout in {path}")
    data = data.replace(OLD_PACKAGE, padded).replace(OLD_DIGEST, digest)
    path.write_bytes(data)
    print(f"patched {path}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", nargs="+", type=pathlib.Path)
    parser.add_argument("--package", default="me.starsovo.mobius")
    parser.add_argument("--keystore", required=True)
    parser.add_argument("--alias", default="mobius")
    parser.add_argument("--storepass", default="REDACTED")
    args = parser.parse_args()
    digest = cert_digest(args.keystore, args.alias, args.storepass)
    for path in args.files:
        patch(path, args.package, digest)
    return 0


if __name__ == "__main__":
    sys.exit(main())
