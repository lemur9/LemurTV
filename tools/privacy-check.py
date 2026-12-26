#!/usr/bin/env python3
"""Check tracked files, optional history and APKs. Never print matching values."""
import argparse
import re
import subprocess
import sys
import zipfile
from pathlib import Path

def git(*args):
    return subprocess.check_output(["git", *args])

rules = {
    "private key": rb"-----BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY-----",
    "access token": rb"(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[\w]{50,}|AKIA[A-Z0-9]{16}|AIza[\w-]{35}|sk-(?:proj-)?[\w-]{32,})",
    "credential URL": rb"https?://[^/\s:@]+:[^/\s@]{3,}@",
    "literal credential": rb"""(?i)\b(?:api[_-]?key|access[_-]?token|password|storePassword|keyPassword|secret|authorization|cookie)["']?\s*[:=]\s*["'](?![$<{])[\w.+/=-]{8,}["']""",
    "private contact": rb"(?i)[0-9]{5,12}@(?:qq|foxmail)\.com\b",
    "private host": rb"(?i)\b[a-z0-9.-]{1,200}[.]xyz\b",
    "local endpoint": rb"https?://(?:192\.168\.|10\.|172\.(?:1[6-9]|2\d|3[01])\.)\d{1,3}\.",
}
patterns = [(name, re.compile(rule)) for name, rule in rules.items()]
blocked = re.compile(r"(?i)(?:^|/)(?:local\.properties|key\.properties|\.env(?:\..*)?|[^/]+\.(?:p12|pfx|jks|keystore|pem|key|apk|aab))$")
issues = set()

def inspect(name, data):
    if blocked.search(name):
        issues.add((name, "restricted file"))
    if name.endswith((".jpg", ".png", ".webp", ".jar", ".so")):
        return
    for label, pattern in patterns:
        # APK libraries include public suffix tables and package namespaces.
        if label == "private host" and name.startswith(("classes", "assets/")):
            if not re.search(rb"(?i)https?://[a-z0-9.-]{1,200}[.]xyz\b", data):
                continue
        if pattern.search(data):
            issues.add((name, label))

def tree():
    for raw in git("ls-files", "-z").split(b"\0"):
        if not raw:
            continue
        path = Path(raw.decode())
        if path.is_symlink() or not path.is_file():
            issues.add((str(path), "missing or symlink"))
            continue
        inspect(str(path), path.read_bytes())

def history(revision):
    commits = git("log", "--format=%H %ae %ce", revision).splitlines()
    for line in commits:
        sha, author, committer = line.split()
        if not all(email.endswith(b"@users.noreply.github.com") for email in (author, committer)):
            issues.add((sha[:9].decode(), "non-private commit email"))
        inspect(sha[:9].decode(), git("show", "-s", "--format=%B", sha))
    for line in git("rev-list", "--objects", revision).splitlines():
        oid, _, name = line.partition(b" ")
        if name and git("cat-file", "-t", oid).strip() == b"blob":
            inspect(oid[:9].decode() + "/" + name.decode(), git("cat-file", "blob", oid))
    print("Commits checked:", len(commits))

def apk(path):
    with zipfile.ZipFile(path) as package:
        for name in package.namelist():
            if blocked.search(name) or name.endswith((".dex", ".xml", ".arsc")) or name.startswith("assets/"):
                data = package.read(name)
                inspect(name, data)
                if name.endswith((".xml", ".arsc")):
                    inspect(name, data.replace(b"\0", b""))
        for abi in ("arm64-v8a", "armeabi-v7a"):
            if "lib/" + abi + "/libmpv.so" not in package.namelist():
                issues.add((abi, "missing player library"))

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--history", metavar="REVISION")
    parser.add_argument("--apk", action="append", default=[])
    args = parser.parse_args()
    if args.history:
        history(args.history)
    for path in args.apk:
        apk(path)
    if not args.apk and not args.history:
        tree()
    for name, reason in sorted(issues):
        print(reason, name, file=sys.stderr)
    print("Findings:", len(issues))
    sys.exit(bool(issues))
