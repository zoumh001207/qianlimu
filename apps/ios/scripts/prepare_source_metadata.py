#!/usr/bin/env python3
"""Record the source corresponding to an iOS build without changing the checkout."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from urllib.parse import quote

REPO = Path(__file__).resolve().parents[3]
REPOSITORY_URL = "https://github.com/zoumh001207/qianlimu"
MINIRTC_URL = "https://github.com/kunkundi/minirtc"
MINIRTC_PATH = "deps/submodules/minirtc"
PATCH_PATH = ".github/actions/minirtc-fork/srtp.patch"


def git(*args, root=None):
    return subprocess.check_output(["git", "-C", str(root or REPO), *args], text=True).rstrip("\n")


def matching_patch(revision, mini_revision):
    """只认可当前提交固定的子模块版本和随附补丁产生的完整工作树。"""
    module = REPO / MINIRTC_PATH
    if git("diff", "--cached", "--name-only", "-z", "--ignore-submodules=none", root=module):
        return None
    # 从提交中读取原始字节，避免本机换行转换影响补丁摘要。
    patch = subprocess.check_output(["git", "-C", str(REPO), "show", f"{revision}:{PATCH_PATH}"])
    with tempfile.TemporaryDirectory(prefix="qlm-ios-source-") as folder:
        # 用临时索引和对象目录重建期望结果，不修改实际签出、暂存区或对象库。
        objects = Path(folder) / "objects"
        objects.mkdir()
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(folder) / "index"),
                   GIT_OBJECT_DIRECTORY=str(objects),
                   GIT_ALTERNATE_OBJECT_DIRECTORIES=git(
                       "rev-parse", "--path-format=absolute", "--git-path", "objects", root=module))

        def expected(*args, data=None):
            return subprocess.run(["git", "-C", str(module), *args], env=env, input=data,
                                  stdout=subprocess.PIPE, check=True).stdout

        expected("read-tree", mini_revision)
        expected("apply", "--cached", "-", data=patch)
        # 补丁本身会增加测试文件。逐项对照临时索引，拒绝缺失、多余或再次编辑的文件。
        if (expected("diff", "--name-only", "-z", "--ignore-submodules=none") or
                expected("ls-files", "--others", "--exclude-standard", "-z")):
            return None
    return {"sha256": hashlib.sha256(patch).hexdigest(),
            "sourceURL": f"{REPOSITORY_URL}/blob/{revision}/{PATCH_PATH}"}


def component_sources(lock, mini_revision):
    """Resolve MiniRTC source and recipe links without rewriting reviewed notices."""
    mini_url = f"{MINIRTC_URL}/tree/{mini_revision}"
    sources = {}
    for component in lock["components"]:
        source = component["source"]
        entry = {}
        if source["kind"] == "repository" and source["url"] == MINIRTC_URL:
            entry.update(version=mini_revision, sourceURL=mini_url)
        recipe = component.get("recipe_path", "")
        if recipe.startswith("deps/submodules/minirtc/"):
            directory = Path(recipe).relative_to("deps/submodules/minirtc").parent
            entry["buildSourceURL"] = f"{mini_url}/{directory.as_posix()}"
        if entry:
            sources[component["id"]] = entry
    return sources


def source_metadata(require_release=False, tag=None):
    revision = git("rev-parse", "HEAD")
    state = git("status", "--porcelain=v1", "-z", "--untracked-files=normal", "--ignore-submodules=none")
    mini_revision = git("rev-parse", "HEAD", root=REPO / MINIRTC_PATH)
    pinned = mini_revision == git("rev-parse", f"{revision}:{MINIRTC_PATH}")
    patch = matching_patch(revision, mini_revision) if pinned and state == f" M {MINIRTC_PATH}\0" else None
    dirty = not pinned or (bool(state) and patch is None)
    tags = git("tag", "--points-at", "HEAD").splitlines()
    if tag:
        if tag not in tags:
            raise ValueError(f"Source tag {tag!r} does not point to the build commit")
    else:
        # 'latest' is a moving alias, never a corresponding-source identifier.
        versions = sorted(t for t in tags if t.startswith(("v", "ios-v")))
        tag = versions[0] if versions else None
    if require_release and (dirty or not tag or not tag.startswith(("v", "ios-v"))):
        raise ValueError("Release source must be a clean checkout of a version tag, with matching submodules")
    lock_path = REPO / "apps/ios/licenses/sources.json"
    lock = json.loads(lock_path.read_text())
    ref = quote(tag if tag and not dirty else revision, safe="")
    return {
        "schemaVersion": 1,
        "repositoryURL": REPOSITORY_URL,
        "revision": revision,
        "tag": tag,
        "isModified": dirty,
        "sourceURL": f"{REPOSITORY_URL}/tree/{ref}",
        "buildInstructionsURL": f"{REPOSITORY_URL}/blob/{ref}/apps/ios/README.md",
        "privacyPolicyURL": f"{REPOSITORY_URL}/blob/{ref}/PRIVACY.md",
        "miniRTCRevision": mini_revision,
        **({"miniRTCPatch": patch} if patch else {}),
        "miniRTCSourceURL": f"{MINIRTC_URL}/tree/{mini_revision}",
        "componentSources": component_sources(lock, mini_revision),
        "toolchain": lock["toolchain"],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--tag", default=os.environ.get("CROSSDESK_SOURCE_TAG") or None)
    parser.add_argument("--require-release", action="store_true",
                        default=os.environ.get("CROSSDESK_RELEASE_BUILD") == "YES")
    args = parser.parse_args()
    metadata = source_metadata(args.require_release, args.tag)
    data = (json.dumps(metadata, ensure_ascii=False, indent=2) + "\n").encode()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    if not args.output.exists() or args.output.read_bytes() != data:
        args.output.write_bytes(data)
    print(f"Recorded iOS source: {metadata['revision']} (modified: {metadata['isModified']})")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"iOS source metadata: {error}", file=sys.stderr)
        sys.exit(1)
