#!/usr/bin/env bash
# Build locally, validate before upload and publish the verified draft only on explicit request.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?Usage: tools/publish.sh vX.Y.Z [--publish] [Gradle options]}
shift
[[ $version =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
publish=no
if [[ ${1:-} == --publish ]]; then publish=yes; shift; fi
repo=lemur9/LemurTV
head=$(git rev-parse HEAD)
[[ $(git branch --show-current) == main && -z $(git status --porcelain) ]]
test -s "docs/RELEASE-${version#v}.md"
git grep -Fq "versionName = \"${version#v}\"" -- app/build.gradle.kts
base=$(git describe --tags --abbrev=0 --match 'v[0-9]*' HEAD^)
python3 tools/privacy-check.py --history "$base..$head"
tools/prepare-release.sh --include-debug :app:lintDebug :app:lintRelease "$@"
out="build/releases/$version-both"
(cd "$out" && sha256sum -c SHA256SUMS.txt)
files=("$out/LemurTV-$version-arm.apk" "$out/LemurTV-$version-arm-debug.apk" "$out/SHA256SUMS.txt")
for file in "${files[@]}"; do test -s "$file"; done
[[ $publish == yes ]] || exit 0
[[ $(git rev-parse HEAD) == "$head" && -z $(git status --porcelain) ]]
[[ $(gh api "repos/$repo/commits/main" --jq .sha) == "$head" ]]
[[ $(gh api "repos/$repo/releases/latest" --jq .tag_name) == "$base" ]]
gh release create "$version" "${files[@]}" --repo "$repo" --draft --target "$head" \
    --title "LemurTV $version" --notes-file "docs/RELEASE-${version#v}.md"
gh release view "$version" --repo "$repo" --json assets,isDraft,targetCommitish |
python3 -c '
import hashlib, json, pathlib, sys
r = json.load(sys.stdin)
local = {p.name: "sha256:" + hashlib.sha256(p.read_bytes()).hexdigest()
         for p in map(pathlib.Path, sys.argv[2:])}
remote = {a["name"]: a["digest"] for a in r["assets"] if a["state"] == "uploaded"}
if not r["isDraft"] or r["targetCommitish"] != sys.argv[1] or local != remote:
    sys.exit("Upload verification failed. Kept draft for inspection.")
' "$head" "${files[@]}"
gh release edit "$version" --repo "$repo" --draft=false --latest
