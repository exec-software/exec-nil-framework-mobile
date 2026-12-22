#!/usr/bin/env python3
"""Run a development command with Git package fetches restricted to local files."""
import argparse
import os
from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT.parent,
                        help="parent of the exec-nil-framework-* checkouts (default: mobile's parent)")
    parser.add_argument("command", nargs=argparse.REMAINDER, help="e.g. sdk/nilbuild fetch --locked")
    args = parser.parse_args()
    if not args.command or not args.root.is_dir():
        parser.error("supply a command and an existing checkout parent")

    # Keep the manifest URLs and lock digests intact. Apply the same local
    # mappings to direct and transitive Git requests, with no network fallback.
    env = dict(os.environ, GIT_ALLOW_PROTOCOL="file")
    env.setdefault("NIL_PACKAGE_CACHE", str(ROOT / ".deps/local-packages"))
    count = int(env.get("GIT_CONFIG_COUNT", "0"))
    for repo in sorted(args.root.glob("exec-nil-framework-*")):
        if not re.fullmatch(r"exec-nil-framework-[a-zA-Z0-9_-]+", repo.name) or not (repo / ".git").exists():
            continue
        env[f"GIT_CONFIG_KEY_{count}"] = f"url.{repo.resolve().as_uri()}.insteadOf"
        env[f"GIT_CONFIG_VALUE_{count}"] = f"https://github.com/exec-software/{repo.name}.git"
        count += 1
    env["GIT_CONFIG_COUNT"] = str(count)
    try:
        os.execvpe(args.command[0], args.command, env)
    except OSError as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
