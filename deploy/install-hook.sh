#!/bin/sh
# deploy/install-hook.sh: one-stop Veridger client hook installer for Codex, Claude Code, and Gemini/Antigravity on
# Linux/macOS. Downloads ledger-client-hook.jar and ledger-hook-resident.jar from GitHub Releases (or uses --jars=<dir>),
# verifies the SSH signature of SHA256SUMS with the pinned release key and then every artifact against it (nothing is
# installed when either fails), installs into a versioned directory (preserving prior versions
# as rollback backup), stops any running resident hook, safely merges PreToolUse entries without clobbering unrelated
# hooks/settings, starts the resident hook program (a server: it runs until it is stopped, so an installation or an update
# leaves it running) and runs a live smoke test on mcp__veridger__ledger_ledger_whoami.
#
# Usage:
#   sh install-hook.sh [--version=latest|v11.0.2] [--jars=<local-dir>] [--hosts=codex,claude,antigravity]
#                      [--java=<path>] [--repo=jaeseongs95/veridger]
# The default version is the release this script belongs to; --version=latest takes the newest release and verifies it the same way.
set -eu
umask 077

VERSION=v11.0.2
VERSION_GIVEN=
REPO=jaeseongs95/veridger
JARS=
HOSTS=codex,claude,antigravity
JAVA=
TMP_DIR=

die() { echo "install-hook.sh: $*" >&2; exit 1; }
cleanup() { [ -z "$TMP_DIR" ] || rm -rf "$TMP_DIR"; }
trap cleanup EXIT INT TERM

for arg in "$@"; do
  case $arg in
    --version=*) VERSION=${arg#*=}; VERSION_GIVEN=1 ;;
    --repo=*) REPO=${arg#*=} ;;
    --jars=*) JARS=${arg#*=} ;;
    --hosts=*) HOSTS=${arg#*=} ;;
    --java=*) JAVA=${arg#*=} ;;
    -h|--help)
      echo "Usage: sh install-hook.sh [--version=latest|v11.0.2] [--jars=<dir>] [--hosts=codex,claude,antigravity] [--java=<path>]"
      exit 0 ;;
    *) die "unknown option: $arg" ;;
  esac
done

for requested in $(printf '%s' "$HOSTS" | tr 'A-Z,' 'a-z '); do
  case $requested in
    codex|claude|antigravity|gemini) ;;
    *) die "unknown host: $requested (expected codex, claude, antigravity or gemini)" ;;
  esac
done

[ -n "$JAVA" ] || JAVA=$(command -v java) || die "Java 25 is required (give --java=<path>)"
command -v python3 >/dev/null 2>&1 || die "python3 is required to merge JSON hook configs safely"

if [ "$VERSION" = "latest" ]; then
  INSTALL_TAG="latest"
elif printf '%s\n' "$VERSION" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
  INSTALL_TAG="${VERSION#v}"
else
  die "invalid --version tag (expected latest or vX.Y.Z)"
fi

verify_sha256_entry() {
  sums_file=$1
  file_path=$2
  file_name=$3
  expected=$(awk -v target="$file_name" '
    { sub(/\r$/, "") }
    $0 ~ /^[0-9a-fA-F]{64}[[:space:]]+\*?[^[:space:]\/\\]+$/ {
      fname = $2; sub(/^\*/, "", fname);
      if (fname == target) { count++; val = tolower($1) }
    }
    END { if (count == 1) print val }
  ' "$sums_file")
  [ -n "$expected" ] || die "SHA256SUMS is missing a unique entry for $file_name"
  if command -v sha256sum >/dev/null 2>&1; then
    actual=$(sha256sum < "$file_path" | awk '{print tolower($1)}')
  elif command -v shasum >/dev/null 2>&1; then
    actual=$(shasum -a 256 < "$file_path" | awk '{print tolower($1)}')
  else
    die "sha256sum or shasum is required to verify SHA256SUMS"
  fi
  [ "$actual" = "$expected" ] || die "SHA-256 verification failed for $file_name"
}

# The public key that signs the releases of Veridger (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk). The
# private key is a secret of the release workflow and is in no repository. Every installer and updater pins this one key
# and nothing can replace it: no option, no environment variable.
RELEASE_SIGNING_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

# verify_release_signature <SHA256SUMS> <SHA256SUMS.sig>: succeeds only when the file is signed by the release key in the
# namespace veridger-release. Otherwise it prints the reason and returns 1: no signature, a damaged or forged one, the
# signature of another key or namespace, a changed SHA256SUMS, or no ssh-keygen all fail. Nothing is installed after a failure.
# ssh-keygen is taken from /usr/bin or /bin first, and from the PATH of the user only when it is in neither.
verify_release_signature() {
  sums_file=$1
  sig_file=$2
  ssh_keygen=
  for candidate in /usr/bin/ssh-keygen /bin/ssh-keygen; do
    if [ -x "$candidate" ]; then ssh_keygen=$candidate; break; fi
  done
  [ -n "$ssh_keygen" ] || ssh_keygen=$(command -v ssh-keygen || true)
  [ -n "$ssh_keygen" ] || { echo "ssh-keygen (OpenSSH 8.0 or newer) is required to verify the release signature"; return 1; }
  [ -s "$sig_file" ] || { echo "the release is not signed: SHA256SUMS.sig is missing or empty, and an unsigned release is not installed"; return 1; }
  allowed_file=$(mktemp) || { echo "cannot create a temporary file to verify the release signature"; return 1; }
  printf 'veridger-release namespaces="veridger-release" %s\n' "$RELEASE_SIGNING_KEY" > "$allowed_file"
  if detail=$("$ssh_keygen" -Y verify -f "$allowed_file" -I veridger-release -n veridger-release -s "$sig_file" < "$sums_file" 2>&1); then
    rm -f "$allowed_file"
    return 0
  fi
  rm -f "$allowed_file"
  detail=$(printf '%s\n' "$detail" | sed -n '1p')
  echo "the signature of SHA256SUMS is not valid for the Veridger release key: the release is not installed (ssh-keygen said: $detail; OpenSSH 8.0 or newer is required)"
  return 1
}

# verify_release_version <SHA256SUMS> <expected tag, or latest>: the first line of a signed SHA256SUMS is "# veridger-release vX.Y.Z".
# It binds the signature to one release, so that the signed files of an older release cannot be put into a newer one. It must
# name the expected tag; with "latest" it must name a release, whichever. Prints the tag, or the reason with return code 1.
verify_release_version() {
  sums_file=$1
  expected=$2
  first_line=$(sed -n '1p' "$sums_file" | tr -d '\r')
  tag=${first_line#'# veridger-release '}
  if [ "$tag" = "$first_line" ] || ! printf '%s\n' "$tag" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
    echo "the signed SHA256SUMS does not name its release (its first line is not '# veridger-release vX.Y.Z'): the release is not installed"
    return 1
  fi
  if [ "$expected" != latest ] && [ "$tag" != "$expected" ]; then
    echo "the signed SHA256SUMS belongs to release $tag, not to $expected: the release is not installed"
    return 1
  fi
  echo "$tag"
}

# A directory of release files that was given with --jars is verified when it carries SHA256SUMS or its signature: both must be
# there, the signature must be valid, and the files must match. A directory of jars that you built yourself has neither and is
# used as it is (a build of your own is not signed).
verify_local_release() {
  [ -e "$JARS/SHA256SUMS" ] || [ -e "$JARS/SHA256SUMS.sig" ] || return 0
  [ -f "$JARS/SHA256SUMS" ] || die "$JARS holds SHA256SUMS.sig but no SHA256SUMS"
  reason=$(verify_release_signature "$JARS/SHA256SUMS" "$JARS/SHA256SUMS.sig") || die "$reason"
  # without --version the directory may be of any release; with it, of that release only
  expected_tag=latest
  [ -z "$VERSION_GIVEN" ] || expected_tag=$VERSION
  release_tag=$(verify_release_version "$JARS/SHA256SUMS" "$expected_tag") || die "$release_tag"
  for f in ledger-client-hook.jar ledger-hook-resident.jar; do
    verify_sha256_entry "$JARS/SHA256SUMS" "$JARS/$f" "$f"
  done
}

if [ -z "$JARS" ]; then
  command -v curl >/dev/null 2>&1 || die "curl is required when --jars is omitted"
  printf '%s\n' "$REPO" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' || die "invalid --repo value"
  if [ "$VERSION" = "latest" ]; then
    BASE_URL="https://github.com/$REPO/releases/latest/download"
  else
    BASE_URL="https://github.com/$REPO/releases/download/$VERSION"
  fi
  TMP_DIR=$(mktemp -d)
  echo "install-hook.sh: downloading Veridger hook JARs from $BASE_URL ..."
  curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/SHA256SUMS" -o "$TMP_DIR/SHA256SUMS" || die "failed to download SHA256SUMS"
  curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/SHA256SUMS.sig" -o "$TMP_DIR/SHA256SUMS.sig" || die "failed to download SHA256SUMS.sig: the release is not signed, and an unsigned release is not installed"
  reason=$(verify_release_signature "$TMP_DIR/SHA256SUMS" "$TMP_DIR/SHA256SUMS.sig") || die "$reason"
  release_tag=$(verify_release_version "$TMP_DIR/SHA256SUMS" "$VERSION") || die "$release_tag"
  echo "install-hook.sh: the signature is valid for release $release_tag"
  for f in ledger-client-hook.jar ledger-hook-resident.jar; do
    curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/$f" -o "$TMP_DIR/$f" || die "failed to download $f"
    verify_sha256_entry "$TMP_DIR/SHA256SUMS" "$TMP_DIR/$f" "$f"
  done
  JARS=$TMP_DIR
else
  verify_local_release
  # jars of your own (--jars) without a --version of a release are installed as "local", not as the version of this script
  [ "$INSTALL_TAG" != "latest" ] && [ -n "$VERSION_GIVEN" ] || INSTALL_TAG="local"
fi

[ -f "$JARS/ledger-client-hook.jar" ] || die "ledger-client-hook.jar not found in $JARS"
[ -f "$JARS/ledger-hook-resident.jar" ] || die "ledger-hook-resident.jar not found in $JARS"

DEST_ROOT="${XDG_DATA_HOME:-$HOME/.local/share}/veridger-hook"
DEST="$DEST_ROOT/$INSTALL_TAG"
mkdir -p "$DEST"
cp -f "$JARS/ledger-client-hook.jar" "$DEST/ledger-client-hook.jar"
cp -f "$JARS/ledger-hook-resident.jar" "$DEST/ledger-hook-resident.jar"
chmod 0644 "$DEST/ledger-client-hook.jar" "$DEST/ledger-hook-resident.jar"

# Stop any running resident process so the new build starts cleanly.
"$JAVA" -jar "$DEST/ledger-client-hook.jar" stop >/dev/null 2>&1 || true

python3 - "$JAVA" "$DEST/ledger-client-hook.jar" "$HOSTS" <<'PY'
import json, pathlib, shutil, sys

java_bin, jar_path, hosts_csv = sys.argv[1], sys.argv[2], sys.argv[3]
hosts = [h.strip().lower() for h in hosts_csv.split(",") if h.strip()]
home = pathlib.Path.home()
jvm = "-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable"
flat_matcher = "^mcp__[A-Za-z0-9_-]+__(?:[A-Za-z0-9_-]+_)?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|link|correct|batch|review|review_correct|whoami)|artifact_(begin|chunk|finish|status|read))$"
agy_matcher = "^(call_mcp_tool|mcp:[A-Za-z0-9._-]+[:/_](?:[A-Za-z0-9._-]+[:/_])?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|link|correct|batch|review|review_correct|whoami)|artifact_(begin|chunk|finish|status|read)))$"

def backup(path: pathlib.Path):
    if path.exists():
        shutil.copy2(path, path.with_suffix(path.suffix + ".bak"))

def is_veridger_entry(entry) -> bool:
    if not isinstance(entry, dict):
        return False
    for h in (entry.get("hooks") or []):
        if isinstance(h, dict) and "ledger-client-hook.jar" in str(h.get("command", "")):
            return True
    return False

def load_json_object(path: pathlib.Path) -> dict:
    if not path.exists():
        return {}
    loaded = json.loads(path.read_text(encoding="utf-8-sig"))
    return loaded if isinstance(loaded, dict) else {}

def merge_pre_tool_use(path: pathlib.Path, client: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    data = load_json_object(path)
    backup(path)
    hooks = data.get("hooks")
    if not isinstance(hooks, dict):
        hooks = {}
        data["hooks"] = hooks
    raw_entries = hooks.get("PreToolUse")
    if not isinstance(raw_entries, list):
        raw_entries = []
    entries = [e for e in raw_entries if not is_veridger_entry(e)]
    entries.append({
        "matcher": flat_matcher,
        "hooks": [{"type": "command", "command": f'"{java_bin}" {jvm} -jar "{jar_path}" {client}', "timeout": 10}]
    })
    hooks["PreToolUse"] = entries
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Updated {client} hook config: {path}")

if "codex" in hosts:
    merge_pre_tool_use(home / ".codex" / "hooks.json", "codex")
if "claude" in hosts:
    merge_pre_tool_use(home / ".claude" / "settings.json", "claude")
if "antigravity" in hosts or "gemini" in hosts:
    p = home / ".gemini" / "config" / "hooks.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    data = load_json_object(p)
    backup(p)
    data.pop("pg-ledger-host-attestation", None)
    data.pop("agent-ledger-host-attestation", None)
    data["veridger-host-attestation"] = {
        "enabled": True,
        "PreToolUse": [{
            "matcher": agy_matcher,
            "hooks": [{"type": "command", "command": f'"{java_bin}" {jvm} -jar "{jar_path}" antigravity', "timeout": 10}]
        }]
    }
    p.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Updated antigravity hook config: {p}")
PY

# The resident program is a server: start it here and wait until it is ready, so that the first call of a host finds it running.
# It keeps running until "java -jar ledger-client-hook.jar stop", a client of another build, or the end of its process (a
# restart of the PC: the first call after that starts it again). A start that fails stops the installation.
"$JAVA" -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "$DEST/ledger-client-hook.jar" start \
  || die "the resident hook program could not be started (see the message above, and resident.log in the state folder under ~/.veridger/resident)"

smoke_hook() {
  client=$1
  event=$2
  expected=$3
  # the hook signs with the host key of this PC (created by this first call): the token is ala4.<author>.<tool>... and the
  # author is the second part in unpadded base64url
  expected_part=$(printf '%s' "$expected" | base64 | tr -d '\n=' | tr '+/' '-_')
  smoke=$(printf '%s' "$event" \
    | "$JAVA" -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable \
      -jar "$DEST/ledger-client-hook.jar" "$client")
  case $smoke in
    *'"_hostAttestation":"ala4.'"$expected_part"'.'*) ;;
    *) die "$client smoke test did not sign _hostAttestation: $smoke" ;;
  esac
}

case ",$HOSTS," in
  *,codex,*) smoke_hook codex '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'codex:install-smoke' ;;
esac
case ",$HOSTS," in
  *,claude,*) smoke_hook claude '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'claude:install-smoke' ;;
esac
case ",$HOSTS," in
  *,antigravity,*|*,gemini,*) smoke_hook antigravity '{"conversationId":"install-smoke","toolCall":{"name":"mcp:veridger:ledger_whoami","args":{}}}' 'gemini:install-smoke' ;;
esac
echo "install-hook.sh: verified ($DEST/ledger-client-hook.jar)."
echo "install-hook.sh: next, print the host key of this PC for the MCP server name of your host and give it to the owner of the ledger,"
echo "  who registers it with host-key-register: \"$JAVA\" -jar \"$DEST/ledger-client-hook.jar\" host-key <server>"
echo "install-hook.sh: if you use Codex, run /hooks in Codex to review and trust the updated hook."
