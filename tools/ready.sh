#!/bin/bash
# Puts a finished file into the branch "upload", from where "Publish a version" (under Actions) publishes it.
#   tools/ready.sh windows 1.0.6 SurgeSetup-1.0.6.exe
# The branch only ever holds this one file, without a history, and is gone after publishing.
set -e
SYSTEM=$1; VERSION=$2; FILE=$(realpath "$3"); cd "$(dirname "$0")/.."
case $SYSTEM in windows) NAME=SurgeSetup.exe;; android) NAME=Surge.apk;; *) echo "windows or android?"; exit 1;; esac
grep -qx "## ${SYSTEM^} $VERSION" CHANGELOG.md || { echo "CHANGELOG.md doesn't say what is new in ${SYSTEM^} $VERSION"; exit 1; }
W=$(mktemp -d); export GIT_INDEX_FILE=$W/index
printf '{"system": "%s", "version": "%s", "file": "%s", "sha256": "%s"}\n' "$SYSTEM" "$VERSION" "$NAME" "$(sha256sum "$FILE" | cut -c1-64)" > "$W/ready.json"
git update-index --add --cacheinfo "100644,$(git hash-object -w --no-filters "$FILE"),$NAME"
git update-index --add --cacheinfo "100644,$(git hash-object -w --no-filters "$W/ready.json"),ready.json"
COMMIT=$(git commit-tree "$(git write-tree)" -m "Surge $VERSION for ${SYSTEM^}, ready to be published")
rm -r "$W"; unset GIT_INDEX_FILE
git push --force origin "$COMMIT:refs/heads/upload"
echo "Ready: $COMMIT"
