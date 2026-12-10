"""Create a candidate commit by merging two exact upstream source snapshots."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


LOCK = ".rooster-upstream.json"
PROTECTED = (".github", ".rooster-ci", LOCK)


def git(*args, stdin=None, env=None, check=True):
    return subprocess.run(
        ("git", *args), input=stdin, env=env, check=check,
        stdout=subprocess.PIPE, text=True, encoding="utf-8",
    )


def index_tree(revision, remove_protected=False, update_lock=None):
    with tempfile.TemporaryDirectory() as temp:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(temp) / "index"))
        git("read-tree", revision, env=env)
        if remove_protected:
            git("rm", "--cached", "-r", "-f", "--ignore-unmatch", "--", *PROTECTED, env=env)
        if update_lock:
            blob = git("hash-object", "-w", "--stdin", stdin=update_lock).stdout.strip()
            git("update-index", "--add", "--cacheinfo", f"100644,{blob},{LOCK}", env=env)
        return git("write-tree", env=env).stdout.strip()


def commit(tree, title, parent=None):
    args = ("-p", parent) if parent else ()
    return git("commit-tree", tree, *args, "-m", title).stdout.strip()


def merge(candidate, label):
    source = git("rev-parse", "--verify", f"{candidate}^{{commit}}").stdout.strip()
    config = json.loads(git("show", f"HEAD:{LOCK}").stdout)
    base = config["commit"]
    if source == base:
        return "", ""
    if not re.fullmatch(r"[a-f0-9]{40}", base):
        raise ValueError("Expected a pinned upstream commit SHA")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._/-]*", label):
        raise ValueError("Invalid upstream release label")

    base_commit = commit(index_tree(base, remove_protected=True), f"Upstream base {base}")
    ours = commit(git("rev-parse", "HEAD^{tree}").stdout.strip(), "RoosterTV source", base_commit)
    theirs = commit(index_tree(source, remove_protected=True), f"Upstream source {source}", base_commit)
    result = git("merge-tree", "--write-tree", "--messages", ours, theirs, check=False)
    if result.returncode:
        if result.returncode == 1:
            print(result.stdout, file=sys.stderr)
            raise SystemExit("Upstream changes conflict with RoosterTV. Review the listed files.")
        raise subprocess.CalledProcessError(result.returncode, result.args)

    config["commit"] = source
    config["version"] = label
    tree = index_tree(result.stdout.splitlines()[0], update_lock=json.dumps(config, indent=2) + "\n")
    head = git("rev-parse", "HEAD").stdout.strip()
    return commit(tree, f"Sync upstream {label}", parent=head), source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", help="Fetched upstream ref")
    parser.add_argument("label", help="Upstream tag or branch name")
    args = parser.parse_args()
    candidate, source = merge(args.candidate, args.label)
    if candidate:
        print(candidate, source)


if __name__ == "__main__":
    main()
