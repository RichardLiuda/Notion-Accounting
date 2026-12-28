#!/usr/bin/env python3
"""Fetch the source pair used by our Android host. The app itself never downloads code."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile


ROOT = Path(__file__).resolve().parents[1] / ".native-deps"
SOURCES = {
    "UiUi": ("02fb4205e49ebdb05eb595f1b6b293a667ec7e55",
             "13deeecffc7668e99dbcfb83f29b4cb9116d5acd333eb0a4533c817cd39dd3b9"),
    "IPR": ("76ece46c9291313af4d88670a339e20ab226c6bd",
            "795986c6e4358a16bd7c01e3cd368c6f900879547ca85f7504b99519c9a0f23b"),
}


def prepare(name, revision, digest):
    target = ROOT / name
    version = target / ".version"
    if version.is_file() and version.read_text().strip() == digest and (target / "CMakeLists.txt").is_file():
        return
    with tempfile.TemporaryDirectory(dir=ROOT) as temp:
        cache = ROOT / (name + "-" + revision + ".tar.gz")
        archive = cache if cache.exists() else Path(temp) / "source.tar.gz"
        if not archive.exists():
            print("Fetching " + name + " " + revision, flush=True)
            subprocess.run([
                "curl", "--proto", "=https", "-fsSL", "--retry", "2", "--max-time", "200",
                "-o", str(archive), f"https://codeload.github.com/ktiays/{name}/tar.gz/{revision}"
            ], check=True)
        if hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
            raise ValueError(f"{name}: unexpected archive SHA-256 at {archive}")
        source = Path(temp) / "src"
        with tarfile.open(archive, mode="r:gz") as tar:
            for item in tar:
                parts = Path(item.name).parts
                if not parts or parts[0] != f"{name}-{revision}" or ".." in parts:
                    raise ValueError("Invalid archive path")
                if item.isdir():
                    continue
                if not item.isfile() or len(parts) < 2:
                    raise ValueError("Unexpected archive member")
                output = source.joinpath(*parts[1:])
                output.parent.mkdir(exist_ok=True, parents=True)
                with tar.extractfile(item) as stream, output.open("wb") as destination:
                    shutil.copyfileobj(stream, destination)
                if item.mode & 0o111:
                    output.chmod(0o755)
        if archive != cache:
            os.replace(archive, cache)
        (source / ".version").write_text(digest)
        if target.exists():
            target.rename(Path(temp) / "old")
        source.rename(target)


if __name__ == "__main__":
    ROOT.mkdir(exist_ok=True)
    for project, pair in SOURCES.items():
        prepare(project, *pair)
