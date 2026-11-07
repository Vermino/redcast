#!/usr/bin/env bash
# Builds a dev APK from the pushed HEAD and publishes it as a release on the private Forgejo repo.
# Dev builds installed on a phone (with a read-only token in Settings) download it on their own
# and install it the next time Redcast is out of sight.
#
#   scripts/publish-dev.sh            # notes are the commit subjects since the last dev build
#   scripts/publish-dev.sh "Notes"
#
# Needs forge-api and forge-token (the agent credentials on this PC). Keeps the newest 5 dev builds.
set -euo pipefail
cd "$(dirname "$0")/.."

repo=Vermino/redcast
api=https://forge.404oak.com/api/v1/repos/$repo
keep=5

if ! git diff --quiet || ! git diff --cached --quiet; then
    echo "Commit your changes first." >&2
    exit 1
fi
sha=$(git rev-parse HEAD)
git fetch -q forge
if ! git branch -r --contains "$sha" | grep -q '^ *forge/'; then
    echo "Push $sha to forge first, so the release points at a commit the repo has." >&2
    exit 1
fi

token_file="$USERPROFILE/.agent-credentials/redcast-updates-token"
[ -n "${USERPROFILE:-}" ] || token_file="$HOME/.agent-credentials/redcast-updates-token"
if [ ! -s "$token_file" ]; then
    echo "No read-only update token at $token_file. Make one with setup-redcast-updates on VM 201 (homelab docs/agent-credentials.md)." >&2
    exit 1
fi

build=$(git rev-list --count HEAD)
base=$(sed -n 's/^ *versionName = "\(.*\)"$/\1/p' app/build.gradle.kts | head -1)
version="$base.$build"
tag="v$version"

if forge-api GET "/repos/$repo/releases/tags/$tag" >/dev/null 2>&1; then
    echo "$tag is already published. Commit something new first." >&2
    exit 1
fi

notes=${1:-}
if [ -z "$notes" ]; then
    last=$(git tag --list "v$base.*" --sort=-v:refname | head -1)
    if [ -n "$last" ]; then notes=$(git log --format='- %s' "$last..HEAD"); else notes=$(git log -1 --format='- %s'); fi
fi

feedback_file="$(dirname "$token_file")/redcast-feedback-token"
[ -s "$feedback_file" ] || echo "No feedback token at $feedback_file: this build can share feedback as text only." >&2
./gradlew -q :app:testDebugUnitTest :app:assembleRelease -PdevBuild="$build" -PdevUpdatesTokenFile="$token_file" -PdevFeedbackTokenFile="$feedback_file"
# Inside the checkout's ignored build folder: Windows curl can't read MSYS paths like /tmp.
apk_dir=app/build/dev-publish
rm -rf "$apk_dir" && mkdir -p "$apk_dir"
trap 'rm -rf "$apk_dir"' EXIT
apk="$apk_dir/redcast-$version.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"

body=$(python -I -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "target_commitish": sys.argv[2], "name": "Redcast " + sys.argv[3], "body": sys.argv[4], "draft": False, "prerelease": False}))' "$tag" "$sha" "$version" "$notes")
id=$(forge-api POST "/repos/$repo/releases" "$body" | python -I -c 'import json,sys; print(json.load(sys.stdin)["id"])')
# A release without its APK is useless to the phone, so take it down again if the upload fails.
undo() { forge-api DELETE "/repos/$repo/releases/$id" >/dev/null; forge-api DELETE "/repos/$repo/tags/$tag" >/dev/null || true; }

# The token goes in a header file, not on the command line where other processes could read it.
header="$apk_dir/auth"
(umask 077; printf 'Authorization: token %s\n' "$(forge-token)" > "$header")
curl -sSf -H @"$header" -F "attachment=@$apk;type=application/vnd.android.package-archive" \
    "$api/releases/$id/assets?name=$(basename "$apk")" >/dev/null || { undo; echo "Upload failed; release removed." >&2; exit 1; }
git fetch -q forge "refs/tags/$tag:refs/tags/$tag"
echo "Published $tag ($(du -h "$apk" | cut -f1)) from $sha"

# Older dev builds: drop the release and its tag, keeping the newest few.
forge-api GET "/repos/$repo/releases?limit=50" | python -I -c '
import json, sys
base, keep = sys.argv[1], int(sys.argv[2])
dev = [r for r in json.load(sys.stdin) if r["tag_name"].startswith("v" + base + ".")]
dev.sort(key=lambda r: int(r["tag_name"].rsplit(".", 1)[1]), reverse=True)
for r in dev[keep:]: print(r["id"], r["tag_name"])
' "$base" "$keep" | tr -d '\r' | while read -r old_id old_tag; do
    forge-api DELETE "/repos/$repo/releases/$old_id" >/dev/null
    forge-api DELETE "/repos/$repo/tags/$old_tag" >/dev/null || true
    git tag -d "$old_tag" >/dev/null 2>&1 || true
    echo "Removed old dev build $old_tag"
done
