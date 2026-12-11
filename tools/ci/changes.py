#!/usr/bin/env python3
"""Decides whether a change can skip the emulator matrix: only when every changed path is documentation.

Docs-only paths (nothing here is built into an APK or read by an emulator test):
  - anything under docs/
  - *.md outside app/ and torture/
  - LICENSE, .github/ISSUE_TEMPLATE/**
Everything else (code, strings.tsv, Gradle, workflows, tools, assets) counts as code and runs the full matrix.

Usage: changes.py <base> <head>   prints run_device=true|false (GitHub output format); with an unknown or
unreachable base it prints true, so a doubt always runs the matrix.
"""
import subprocess
import sys


def is_docs_only_path(path: str) -> bool:
    if path.startswith("docs/"):
        return True
    if path == "LICENSE" or path.startswith(".github/ISSUE_TEMPLATE/"):
        return True
    if path.endswith(".md") and not path.startswith(("app/", "torture/")):
        return True
    return False


def docs_only(paths) -> bool:
    paths = [p for p in paths if p]
    return bool(paths) and all(is_docs_only_path(p) for p in paths)


def changed_paths(base: str, head: str):
    out = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", f"{base}...{head}"],
        check=True, capture_output=True, text=True,
    ).stdout
    return out.splitlines()


def main(argv) -> int:
    base, head = (argv + ["", ""])[:2]
    run = True
    if base and head and set(base) != {"0"}:
        try:
            paths = changed_paths(base, head)
            run = not docs_only(paths)
            print(f"{len(paths)} changed path(s); docs only: {not run}", file=sys.stderr)
            for p in paths[:50]:
                print(f"  {p}", file=sys.stderr)
        except subprocess.CalledProcessError as e:
            print(f"git diff failed ({e.stderr.strip()}); running the full matrix", file=sys.stderr)
    print(f"run_device={'true' if run else 'false'}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
