#!/usr/bin/env bash
set -euo pipefail

DRY_RUN=false
if [[ "${1:-}" == "--dry-run" ]]; then
  DRY_RUN=true
elif [[ -n "${1:-}" ]]; then
  echo "Usage: $0 [--dry-run]" >&2
  exit 2
fi

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

REPO_SLUG="$(awk -F= '/^[[:space:]]*githubReleaseRepo[[:space:]]*=/{sub(/^[^=]*=/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, ""); print; exit}' gradle.properties)"
if [[ ! "$REPO_SLUG" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
  echo "Error: Set githubReleaseRepo=<owner>/<repo> in gradle.properties before publishing." >&2
  exit 1
fi

if [[ "$DRY_RUN" == false ]]; then
  if [[ ! -f "keystore.properties" ]]; then
    echo "Error: keystore.properties not found; refusing to publish a debug-signed release APK." >&2
    exit 1
  fi
  STORE_FILE="$(awk -F= '/^[[:space:]]*storeFile[[:space:]]*=/{sub(/^[^=]*=/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, ""); print; exit}' keystore.properties)"
  if [[ -z "$STORE_FILE" ]]; then
    echo "Error: storeFile is not configured in keystore.properties." >&2
    exit 1
  fi
  RESOLVED_STORE_FILE="$STORE_FILE"
  if [[ "$STORE_FILE" != /* ]]; then
    RESOLVED_STORE_FILE="app/$STORE_FILE"
  fi
  if [[ ! -f "$RESOLVED_STORE_FILE" ]]; then
    echo "Error: Release keystore configured in keystore.properties was not found on disk." >&2
    exit 1
  fi
  if [[ -n "$(git status --porcelain)" ]]; then
    echo "Error: Working tree has uncommitted changes. Commit or stash before publishing." >&2
    exit 1
  fi
  if ! command -v gh >/dev/null 2>&1; then
    echo "Error: GitHub CLI (gh) not found. Install with: brew install gh && gh auth login" >&2
    exit 1
  fi
  gh auth status >/dev/null
  git remote get-url origin >/dev/null 2>&1 || {
    echo "Error: Git remote 'origin' is not configured." >&2
    exit 1
  }
fi

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

./gradlew testDebugUnitTest lintDebug
./gradlew assembleRelease

BUILD_APK="$HOME/.cache/workout-tracker-android-build/app/outputs/apk/release/app-release.apk"
META_JSON="$HOME/.cache/workout-tracker-android-build/app/outputs/apk/release/output-metadata.json"
if [[ ! -f "$BUILD_APK" || ! -f "$META_JSON" ]]; then
  echo "Error: Release APK or output-metadata.json not found under $HOME/.cache/workout-tracker-android-build." >&2
  exit 1
fi

mkdir -p releases
cp "$BUILD_APK" releases/workout-tracker.apk
SHA256="$(shasum -a 256 releases/workout-tracker.apk | awk '{print tolower($1)}')"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

read -r PKG_NAME VERSION_CODE VERSION_NAME < <(
  python3 - "$META_JSON" "$TMP_DIR/release.json" "$SHA256" <<'PY'
import json, sys
meta_path, out_path, sha256 = sys.argv[1], sys.argv[2], sys.argv[3]
with open(meta_path, encoding="utf-8") as f:
    meta = json.load(f)
el = meta["elements"][0]
pkg = meta["applicationId"]
code = int(el["versionCode"])
name = str(el["versionName"])
manifest = {
    "packageName": pkg,
    "versionCode": code,
    "versionName": name,
    "apkFileName": "workout-tracker.apk",
    "sha256": sha256,
}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2)
    f.write("\n")
print(pkg, code, name)
PY
)

TAG="v${VERSION_NAME}"
echo "Built ${PKG_NAME} ${VERSION_NAME} (code ${VERSION_CODE}), sha256=${SHA256}"

if [[ "$DRY_RUN" == true ]]; then
  echo "[dry-run] Generated release.json:"
  cat "$TMP_DIR/release.json"
  echo "[dry-run] Would push origin main and create GitHub Release ${TAG} on ${REPO_SLUG}"
  exit 0
fi

git push origin main
gh release create "$TAG" releases/workout-tracker.apk "$TMP_DIR/release.json" \
  --repo "$REPO_SLUG" \
  --title "Workout Tracker ${VERSION_NAME}" \
  --latest \
  --generate-notes
echo "Published GitHub Release ${TAG} to https://github.com/${REPO_SLUG}/releases/tag/${TAG}"
