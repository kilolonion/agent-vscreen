#!/usr/bin/env python3
"""Tag release: reuse the main-branch results for the tagged commit instead of building and testing it again.

Reuse needs both of these, otherwise the tag run falls back to the full build and emulator matrix:
  - CI: a successful `push` run of ci.yml on main for exactly this commit that still holds its
    `unsigned-release-apk` artifact (the release job signs that APK);
  - Device tests: a successful `push` run of device.yml on main whose matrix really ran (its `build` job succeeded)
    for this commit, or for an ancestor when everything after it is documentation only (tools/ci/changes.py).
Runs for this commit that are still queued or running are waited for (a release is usually started right after the
merge), up to --wait-minutes.

Prints GitHub outputs: reuse=true|false, ci_run_id=<id>, device_run_id=<id>.
"""
import argparse
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from changes import docs_only  # noqa: E402

ARTIFACT = "unsigned-release-apk"


def api(path):
    out = subprocess.run(["gh", "api", path], check=True, capture_output=True, text=True).stdout
    return json.loads(out)


def log(msg):
    print(msg, file=sys.stderr, flush=True)


def main_push_runs(repo, workflow, extra=""):
    data = api(f"repos/{repo}/actions/workflows/{workflow}/runs?event=push&branch=main&per_page=50{extra}")
    return [
        r for r in data.get("workflow_runs", [])
        if r.get("head_branch") == "main" and (r.get("head_repository") or {}).get("full_name") == repo
    ]


def pending(runs, sha):
    return [r for r in runs if r["head_sha"] == sha and r["status"] != "completed"]


def ci_run_with_apk(repo, runs, sha):
    for r in sorted(runs, key=lambda r: r["created_at"], reverse=True):
        if r["head_sha"] != sha or r["status"] != "completed":
            continue
        if r["conclusion"] != "success":
            log(f"CI run {r['id']} for {sha[:7]} concluded {r['conclusion']}")
            return None
        arts = api(f"repos/{repo}/actions/runs/{r['id']}/artifacts?per_page=100").get("artifacts", [])
        if any(a["name"] == ARTIFACT and not a.get("expired") for a in arts):
            return r
        log(f"CI run {r['id']} has no live {ARTIFACT} artifact")
        return None
    log(f"No completed CI push run on main for {sha[:7]}")
    return None


def matrix_ran(repo, run_id):
    jobs = api(f"repos/{repo}/actions/runs/{run_id}/jobs?per_page=100").get("jobs", [])
    return any(j["name"] == "build" and j.get("conclusion") == "success" for j in jobs)


def device_run_covering(repo, runs, sha):
    for r in sorted(runs, key=lambda r: r["created_at"], reverse=True):
        if r["status"] != "completed":
            continue
        if r["head_sha"] == sha and r["conclusion"] != "success":
            log(f"Device run {r['id']} for {sha[:7]} concluded {r['conclusion']}")
            continue
        if r["conclusion"] != "success" or not matrix_ran(repo, r["id"]):
            continue
        if r["head_sha"] == sha:
            return r
        cmp = api(f"repos/{repo}/compare/{r['head_sha']}...{sha}")
        files = [f["filename"] for f in cmp.get("files", [])]
        if cmp.get("status") == "identical":
            return r
        if cmp.get("status") != "ahead":
            continue  # a newer or unrelated main commit, not an ancestor of this one
        if len(files) < 300 and docs_only(files):
            log(f"Device run {r['id']} at {r['head_sha'][:7]}: only documentation changed since ({len(files)} files)")
            return r
        # The newest run that really tested code is the only candidate; an older one cannot cover newer code.
        log(f"Device run {r['id']} at {r['head_sha'][:7]}: code changed since ({cmp.get('status')}, {len(files)} files)")
        return None
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY"))
    ap.add_argument("--sha", default=os.environ.get("GITHUB_SHA"))
    ap.add_argument("--wait-minutes", type=float, default=80)
    ap.add_argument("--poll-seconds", type=float, default=30)
    a = ap.parse_args()
    deadline = time.time() + a.wait_minutes * 60
    while True:
        ci_runs = main_push_runs(a.repo, "ci.yml", f"&head_sha={a.sha}")
        dev_runs = main_push_runs(a.repo, "device.yml")
        waiting = pending(ci_runs, a.sha) + pending(dev_runs, a.sha)
        if not waiting:
            break
        if time.time() > deadline:
            log("Timed out waiting for main runs: " + ", ".join(str(r["id"]) for r in waiting))
            print("reuse=false")
            return 0
        log("Waiting for main runs of this commit: " + ", ".join(f"{r['name']} {r['id']} ({r['status']})" for r in waiting))
        time.sleep(a.poll_seconds)

    ci = ci_run_with_apk(a.repo, ci_runs, a.sha)
    dev = device_run_covering(a.repo, dev_runs, a.sha) if ci else None
    if ci and dev:
        log(f"Reusing CI run {ci['html_url']} and Device run {dev['html_url']}")
        print("reuse=true")
        print(f"ci_run_id={ci['id']}")
        print(f"device_run_id={dev['id']}")
    else:
        log("No reusable main results: running the full build and emulator matrix")
        print("reuse=false")
    return 0


if __name__ == "__main__":
    sys.exit(main())
