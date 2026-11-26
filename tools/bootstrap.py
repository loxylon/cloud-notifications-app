#!/usr/bin/env python3
"""Download pinned Android compilation tools with verified artifact digests."""
import hashlib
import io
import os
from pathlib import Path
import urllib.request
import zipfile

ROOT = Path(os.environ.get("MLWATCH_TOOLS", "/workspace/mlwatch-tools"))
ARTIFACTS = [
    ("https://dl.google.com/android/repository/platform-35_r02.zip",
     "0bb560a90a7a2cbd0dd8348224d518b638fe7949", "sha1", "platform.zip"),
    ("https://dl.google.com/android/repository/build-tools_r35_linux.zip",
     "2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc", "sha1", "build-tools.zip"),
    ("https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.39.0/ecj-3.39.0.jar",
     "01f5a92ac19bb2b3bf85e295a68f2c73c264369109158b566ce9b490af982948", "sha256", "ecj.jar"),
    ("https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar",
     "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed", "sha256", "json.jar"),
]


def main():
    ROOT.mkdir(parents=True, exist_ok=True)
    for url, digest, algorithm, name in ARTIFACTS:
        cached = ROOT / name
        if cached.exists():
            data = cached.read_bytes()
        else:
            with urllib.request.urlopen(url, timeout=120) as response:
                data = response.read()
        if hashlib.new(algorithm, data).hexdigest() != digest:
            raise RuntimeError("Artifact verification failed for " + name)
        cached.write_bytes(data)
        if name.endswith(".zip"):
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                for entry in archive.infolist():
                    target = (ROOT / entry.filename).resolve()
                    if not target.is_relative_to(ROOT.resolve()):
                        raise RuntimeError("Unsafe archive member")
                archive.extractall(ROOT)
                for entry in archive.infolist():
                    target = ROOT / entry.filename
                    if target.is_file() and entry.external_attr >> 16:
                        target.chmod(entry.external_attr >> 16)
        print("Verified", name)


if __name__ == "__main__":
    main()
