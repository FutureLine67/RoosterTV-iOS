"""Create a candidate commit by merging two exact upstream source snapshots."""

import argparse
import policy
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
    result = subprocess.run(
        ("git", *args), input=stdin.encode("utf-8") if stdin is not None else None,
        env=env, check=check, stdout=subprocess.PIPE,
    )
    result.stdout = result.stdout.decode("utf-8").replace("\r\n", "\n")
    return result


def index_tree(revision, remove_protected=False, update_lock=None):
    with tempfile.TemporaryDirectory() as temp:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(temp) / "index"))
        git("read-tree", revision, env=env)
        if remove_protected:
            # Preserve absent optional gitlinks. An upstream pointer bump must
            # not reintroduce a path omitted by this platform's packaging.
            optional = ('MPVKit', 'vendor/quickjs-kt', 'libass-android', 'libmpv-android')
            for entry in git('ls-tree', revision, '--', *optional).stdout.splitlines():
                if entry.startswith('160000 '):
                    path = entry.split('\t', 1)[1]
                    if not git('ls-tree', 'HEAD', '--', path).stdout:
                        git('update-index', '--force-remove', '--', path, env=env)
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
    result = subprocess.run(["git", "merge-tree", "--write-tree", "--messages", "-z", ours, theirs],
                            stdout=subprocess.PIPE)
    if result.returncode not in (0, 1):
        raise subprocess.CalledProcessError(result.returncode, result.args)
    tree, _, records = result.stdout.partition(b'\0')
    tree = tree.decode()
    pending = []
    if result.returncode:
        stages, _, info = records.partition(b'\0\0')
        # Rename, directory, mode and delete conflicts need an explicit decision.
        fields = iter(info.rstrip(b'\0').split(b'\0'))
        for count in fields:
            paths = [next(fields).decode() for _ in range(int(count))]
            kind, message = next(fields), next(fields)
            if kind.startswith(b'CONFLICT') and kind != b'CONFLICT (contents)':
                pending.extend(paths)
        if stages:
            tree, unresolved = policy.resolve(tree, stages.split(b'\0'))
            pending.extend(unresolved)
        else:
            pending.append('Unclassified Git tree conflict')
    pending.extend(policy.check_links(tree))
    if pending:
        report = "Manual review required for " + source + " against " + git("rev-parse", "HEAD").stdout
        report += "\n".join(json.dumps(item, ensure_ascii=False) for item in sorted(set(pending))) + "\n"
        print(report, file=sys.stderr)
        if os.getenv('RUNNER_TEMP'):
            Path(os.environ['RUNNER_TEMP'], 'upstream-review.txt').write_text(report, encoding='utf-8')
        raise SystemExit(3)

    config["commit"] = source
    config["version"] = label
    tree = index_tree(tree, update_lock=json.dumps(config, indent=2) + "\n")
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
