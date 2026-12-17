"""Conservative conflict handling for the RoosterTV snapshot merger."""
from pathlib import Path
import os
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

# Only literal release metadata is ours to keep. Never mask build logic.
VERSIONS = {
    "app/build.gradle.kts": rb'        version(?:Code = [0-9]+|Name = "[\w.+-]+")',
    "iosApp/Configuration/Version.xcconfig": rb'(?:MARKETING_VERSION|CURRENT_PROJECT_VERSION)=[\w.+-]+',
    "composeApp/Configuration/DesktopVersion.properties": rb'VERSION_(?:NAME|CODE)=[\w.+-]+',
    "manifest": rb'(?:major|minor|build)_version=\d+',
}


def git(*args, data=None, env=None):
    return subprocess.check_output(["git", *args], input=data, env=env)


def brand(text):
    # Do not rename XML identifiers, URLs, code references or licenses wholesale.
    return re.sub(rb'(?<![\w./])Nuvio(?: ?TV)?(?![\w/]|\.[a-zA-Z])', b'Rooster TV', text)


def resolve_text(path, base, ours, theirs):
    if any(b'\0' in part for part in (base, ours, theirs)):
        return None
    base, ours, theirs = [part.replace(b'\r\n', b'\n') for part in (base, ours, theirs)]
    xml = re.search(r'(?:^|/)values[^/]*/strings[^/]*\.xml$', path)
    if xml and b'Rooster TV' in ours:
        # Normalize only names already rebranded in this file, then perform
        # a real three-way merge so neighboring translations are retained.
        base, theirs = brand(base), brand(theirs)
    if path in VERSIONS:
        pattern = re.compile(rb'^(?:' + VERSIONS[path] + rb')$', re.M)
        for line in pattern.findall(base):
            key = line.split(b'=')[0]
            find = lambda part: [s for s in pattern.findall(part) if s.split(b'=')[0] == key]
            old, local, new = find(base), find(ours), find(theirs)
            if len(old) == len(local) == len(new) == 1 and old != local:
                base = pattern.sub(lambda m: local[0] if m[0] == old[0] else m[0], base)
                theirs = pattern.sub(lambda m: local[0] if m[0] == new[0] else m[0], theirs)
    with tempfile.TemporaryDirectory() as folder:
        files = [Path(folder, name) for name in ('local', 'base', 'upstream')]
        for file, data in zip(files, (ours, base, theirs)):
            file.write_bytes(data)
        result = subprocess.run(['git', 'merge-file', '-p', *files], stdout=subprocess.PIPE)
    if result.returncode:
        return None
    if xml:
        try:
            root = ET.fromstring(result.stdout)
        except ET.ParseError:
            return None
        keys = [(item.tag, item.get('name')) for item in root if item.get('name')]
        if len(keys) != len(set(keys)):
            return None
    return result.stdout


def resolve(tree, stages):
    conflicts = {}
    for entry in stages:
        meta, raw = entry.split(b'\t', 1)
        mode, oid, stage = meta.decode().split()
        conflicts.setdefault(raw.decode(), {})[int(stage)] = (mode, oid)
    remaining = []
    with tempfile.TemporaryDirectory() as folder:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(folder, 'index')))
        git('read-tree', tree, env=env)
        for path, versions in conflicts.items():
            modes = {v[0] for v in versions.values()}
            if set(versions) == {1, 2, 3} and modes == {'100644'}:
                parts = [git('cat-file', 'blob', versions[i][1]) for i in (1, 2, 3)]
                merged = resolve_text(path, *parts)
                if merged is not None:
                    oid = git('hash-object', '-w', '--stdin', data=merged).decode().strip()
                    git('update-index', '--add', '--cacheinfo', '100644', oid, path, env=env)
                    continue
            remaining.append(path)
        return git('write-tree', env=env).decode().strip(), remaining


def check_links(tree):
    links = {entry.split(b'\t', 1)[1] for entry in git('ls-tree', '-rz', tree).split(b'\0')
             if entry.startswith(b'160000 ')}
    if not links:
        return []
    config = subprocess.run(['git', 'config', '--blob', tree + ':.gitmodules', '--null', '--list'],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    fields = dict(row.split(b'\n', 1) for row in config.stdout.split(b'\0') if b'\n' in row)
    mapped = {path for key, path in fields.items() if key.endswith(b'.path') and fields.get(key[:-5] + b'.url')}
    return ['Missing submodule URL for ' + p.decode() for p in sorted(links - mapped)]
