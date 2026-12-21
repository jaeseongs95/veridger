#!/bin/sh
# deploy/install-hook.sh: one-stop Veridger client hook installer for Codex, Claude Code, and Gemini/Antigravity on
# Linux/macOS. Downloads ledger-client-hook.jar, ledger-hook-resident.jar and ledger-cli.jar from GitHub Releases (or uses --jars=<dir>),
# verifies the SSH signature of SHA256SUMS with the pinned release key and then every artifact against it (nothing is
# installed when either fails), installs into a versioned directory (preserving prior versions
# as rollback backup), stops any running resident hook, safely merges PreToolUse entries without clobbering unrelated
# hooks/settings, starts the resident hook program (a server: it runs until it is stopped, so an installation or an update
# leaves it running), registers it to start at login (a systemd user service on Linux, a launchd agent on macOS: the resident
# program is gone after a restart of the PC; --no-autostart does not register it and removes the registration of an earlier
# installation), puts the ledger-cli command on this PC (ledger-cli.jar in ~/.local/share/veridger-cli/<version>, and the command
# ledger-cli in ~/.local/bin, or in the folder of --cli-bin: it runs that jar with the Java of this installation, which the files
# of an attachment need: ledger-cli attachments-upload and attachments-download) and runs a live smoke test on
# mcp__veridger__ledger_ledger_whoami. The smoke test runs the command that is
# stored in the configuration of each host, in a shell like the one in which that host runs it (sh -c), so a stored command
# that its host cannot run fails the installation here.
#
# Usage:
#   sh install-hook.sh [--version=latest|v17.0.2] [--jars=<local-dir>] [--hosts=codex,claude,antigravity]
#                      [--java=<path>] [--repo=jaeseongs95/veridger] [--no-autostart] [--cli-bin=<dir>]
# The default version is the release this script belongs to; --version=latest takes the newest release and verifies it the same way.
set -eu
umask 077

VERSION=v17.0.2
VERSION_GIVEN=
REPO=jaeseongs95/veridger
JARS=
HOSTS=codex,claude,antigravity
JAVA=
AUTOSTART=1
CLI_BIN=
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
    --no-autostart) AUTOSTART=0 ;;
    --cli-bin=*) CLI_BIN=${arg#*=} ;;
    -h|--help)
      echo "Usage: sh install-hook.sh [--version=latest|v17.0.2] [--jars=<dir>] [--hosts=codex,claude,antigravity] [--java=<path>] [--no-autostart] [--cli-bin=<dir>]"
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

[ -n "$CLI_BIN" ] || CLI_BIN="$HOME/.local/bin"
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
    NF == 2 && $0 ~ /^[0-9a-fA-F]+[[:space:]]+\*?[^[:space:]\/\\]+$/ && length($1) == 64 {
      file_name = $2; sub(/^\*/, "", file_name);
      if (file_name == target) { count++; val = tolower($1) }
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
  # the jar of the ledger-cli command is checked too when the directory has it (the directory of a release always has)
  if [ -f "$JARS/ledger-cli.jar" ]; then verify_sha256_entry "$JARS/SHA256SUMS" "$JARS/ledger-cli.jar" ledger-cli.jar; fi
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
  if [ "$INSTALL_TAG" = "latest" ]; then INSTALL_TAG="${release_tag#v}"; fi
  for f in ledger-client-hook.jar ledger-hook-resident.jar ledger-cli.jar; do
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
import contextlib, json, os, pathlib, shlex, shutil, sys, tempfile

java_bin, jar_path, hosts_csv = sys.argv[1], sys.argv[2], sys.argv[3]
hosts = [h.strip().lower() for h in hosts_csv.split(",") if h.strip()]
home = pathlib.Path.home()
jvm = "-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable"
flat_matcher = "^mcp__[A-Za-z0-9_-]+__(?:[A-Za-z0-9_-]+_)?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|record_verification|link|correct|batch|review|review_correct|whoami|adr_save|test_case_save|test_sync|test_results|rule_propose|rules_ack|rule_drafts|rule_decide|rules_publish|get|issue|spec|task|criterion|history|search|issues|specs|tasks|criteria|attention|stats|projects|codes|adr|adrs|verifications|verification|tests|rules)|artifact_(begin|chunk|finish|status|read))$"
agy_matcher = "^(call_mcp_tool|mcp:[A-Za-z0-9._-]+[:/_](?:[A-Za-z0-9._-]+[:/_])?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|record_verification|link|correct|batch|review|review_correct|whoami|adr_save|test_case_save|test_sync|test_results|rule_propose|rules_ack|rule_drafts|rule_decide|rules_publish|get|issue|spec|task|criterion|history|search|issues|specs|tasks|criteria|attention|stats|projects|codes|adr|adrs|verifications|verification|tests|rules)|artifact_(begin|chunk|finish|status|read)))$"

def hook_command(client: str) -> str:
    # the paths are words of a shell command: shlex.quote leaves a plain path as it is and quotes one with a space, a quote or a $
    return f"{shlex.quote(java_bin)} {jvm} -jar {shlex.quote(jar_path)} {client}"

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
    raw = path.read_text(encoding="utf-8-sig")
    if not raw.strip():
        return {}
    loaded = json.loads(raw)
    if not isinstance(loaded, dict):
        raise ValueError(f"{path}: expected top-level JSON object")
    return loaded

def write_json_atomic(path: pathlib.Path, data: dict):
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(data, indent=2, ensure_ascii=False) + "\n"
    fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=path.name + ".", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(text)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp_name, path)
    except Exception:
        # the temporary file is gone when os.replace moved it before the failure
        with contextlib.suppress(FileNotFoundError):
            os.unlink(tmp_name)
        raise

def merge_pre_tool_use(path: pathlib.Path, client: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    data = load_json_object(path)
    # "hooks" is an object and its "PreToolUse" an array when they have a value (null is no value): any other value is refused,
    # not replaced
    if data.get("hooks") is not None and not isinstance(data["hooks"], dict):
        raise ValueError(f'{path}: expected "hooks" to be a JSON object')
    if data.get("hooks") is None:
        data["hooks"] = {}
    hooks = data["hooks"]
    if hooks.get("PreToolUse") is not None and not isinstance(hooks["PreToolUse"], list):
        raise ValueError(f'{path}: expected "hooks.PreToolUse" to be a JSON array')
    raw_entries = hooks.get("PreToolUse") or []
    backup(path)
    entries = [e for e in raw_entries if not is_veridger_entry(e)]
    entries.append({
        "matcher": flat_matcher,
        "hooks": [{"type": "command", "command": hook_command(client), "timeout": 10}]
    })
    hooks["PreToolUse"] = entries
    write_json_atomic(path, data)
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
            "hooks": [{"type": "command", "command": hook_command("antigravity"), "timeout": 10}]
        }]
    }
    write_json_atomic(p, data)
    print(f"Updated antigravity hook config: {p}")
PY

# The resident program is a server: start it here and wait until it is ready, so that the first call of a host finds it running.
# It keeps running until "java -jar ledger-client-hook.jar stop", a client of another build, or the end of its process (a
# restart of the PC: the first call after that starts it again). A start that fails stops the installation; the hook jars and
# the configurations of the hosts are in place by then, so the message says what was done, what was not, and what to run.
start_failed() {
  echo "install-hook.sh: the resident hook program could not be started (exit code $1; the message of the hook is above)." >&2
  echo "install-hook.sh: done before the failure: the hook jars were installed in $DEST, and the hook was written into the configuration of these hosts:" >&2
  for requested in $(printf '%s' "$HOSTS" | tr 'A-Z,' 'a-z '); do
    case $requested in
      codex) echo "  codex: $HOME/.codex/hooks.json" >&2 ;;
      claude) echo "  claude: $HOME/.claude/settings.json" >&2 ;;
      *) echo "  $requested: $HOME/.gemini/config/hooks.json" >&2 ;;
    esac
  done
  echo "install-hook.sh: not done: the start at login, the ledger-cli command and the smoke test." >&2
  echo "install-hook.sh: the program may still be starting; its log is resident.log in its state folder under ~/.veridger/resident." >&2
  echo "install-hook.sh: run this installer again with the same options: it does the remaining steps." >&2
  exit 1
}
"$JAVA" -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "$DEST/ledger-client-hook.jar" start \
  || start_failed $?

# The resident program does not survive a restart of the PC. It is registered to start at login: a systemd user
# service on Linux, a launchd agent on macOS. The service runs "start", which returns when the program is ready and does nothing
# when it runs already. A registration that fails is a warning, not a failure: without it the first call of a host after a
# restart starts the program, as before. It names the jar of this installation, so every installation or update writes it again.
AUTOSTART_NAME=veridger-hook-resident
AUTOSTART_LABEL=org.veridger.hook-resident
HOOK_JVM_FLAGS="-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable"

autostart_warn() { echo "install-hook.sh: warning: $*" >&2; }

# one word of a systemd command line: in double quotes, with \ " % and $ escaped (systemd.service(5), "Command lines")
systemd_word() {
  printf '"%s"' "$(printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/%/%%/g' -e 's/\$/$$/g')"
}

# the text of an XML element
xml_text() { printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g'; }

absolute_java() {
  case $JAVA in
    /*) printf '%s' "$JAVA" ;;
    */*) printf '%s/%s' "$(cd "$(dirname "$JAVA")" && pwd)" "$(basename "$JAVA")" ;;
    *) command -v "$JAVA" || printf '%s' "$JAVA" ;;
  esac
}

autostart_files() {
  UNIT_FILE="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/$AUTOSTART_NAME.service"
  PLIST_FILE="$HOME/Library/LaunchAgents/$AUTOSTART_LABEL.plist"
}

register_autostart() {
  autostart_files
  java_abs=$(absolute_java)
  jar_abs="$DEST/ledger-client-hook.jar"
  if command -v launchctl >/dev/null 2>&1; then
      mkdir -p "$(dirname "$PLIST_FILE")"
      {
        echo '<?xml version="1.0" encoding="UTF-8"?>'
        echo '<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">'
        echo '<plist version="1.0">'
        echo '<dict>'
        echo "  <key>Label</key><string>$AUTOSTART_LABEL</string>"
        echo '  <key>ProgramArguments</key>'
        echo '  <array>'
        printf '    <string>%s</string>\n' "$(xml_text "$java_abs")"
        for flag in $HOOK_JVM_FLAGS; do printf '    <string>%s</string>\n' "$(xml_text "$flag")"; done
        printf '    <string>-jar</string>\n    <string>%s</string>\n    <string>start</string>\n' "$(xml_text "$jar_abs")"
        echo '  </array>'
        echo '  <key>RunAtLoad</key><true/>'
        # launchd kills what is left of the process group of a job when the job ends; the resident program is started by the job and has to outlive it
        echo '  <key>AbandonProcessGroup</key><true/>'
        echo '</dict>'
        echo '</plist>'
      } > "$PLIST_FILE"
      domain="gui/$(id -u)"
      launchctl bootout "$domain/$AUTOSTART_LABEL" >/dev/null 2>&1 || true
      if launchctl bootstrap "$domain" "$PLIST_FILE"; then
        echo "install-hook.sh: registered the launchd agent $AUTOSTART_LABEL ($PLIST_FILE): the resident hook program starts at every login."
      else
        autostart_warn "launchctl bootstrap failed: the resident hook program is not registered to start at login"
      fi
  elif command -v systemctl >/dev/null 2>&1; then
      mkdir -p "$(dirname "$UNIT_FILE")"
      start_words="$(systemd_word "$java_abs")"
      for flag in $HOOK_JVM_FLAGS; do start_words="$start_words $(systemd_word "$flag")"; done
      start_words="$start_words $(systemd_word -jar) $(systemd_word "$jar_abs")"
      {
        echo "# Written by deploy/install-hook.sh: starts the resident program of the Veridger client hook at login. Do not edit: the next run replaces this file."
        echo '[Unit]'
        echo 'Description=Veridger client hook: resident program'
        echo '[Service]'
        echo 'Type=oneshot'
        echo 'RemainAfterExit=yes'
        echo 'TimeoutStartSec=120'
        # "start" starts the resident program in the control group of this service and returns when it is ready. When "start"
        # fails (out of time while the program is still starting), the service fails, and the default KillMode=control-group
        # would kill the program that was about to be ready; KillMode=process ends only the process of the command, which has
        # ended already. A stop of the service runs ExecStop ("stop"), which ends the program itself.
        echo 'KillMode=process'
        echo "ExecStart=$start_words start"
        echo "ExecStop=$start_words stop"
        echo '[Install]'
        echo 'WantedBy=default.target'
      } > "$UNIT_FILE"
      if systemctl --user daemon-reload && systemctl --user enable "$AUTOSTART_NAME.service"; then
        echo "install-hook.sh: registered the systemd user service $AUTOSTART_NAME ($UNIT_FILE): the resident hook program starts at every login."
        echo "install-hook.sh: to start it at boot, before a login, run once: loginctl enable-linger \"\$USER\""
      else
        autostart_warn "systemctl --user failed (no user session?): the resident hook program is not registered to start at login"
      fi
  else
      autostart_warn "neither launchctl nor systemctl is available: the resident hook program is not registered to start at login"
  fi
}

unregister_autostart() {
  autostart_files
  if [ -f "$PLIST_FILE" ]; then
    if command -v launchctl >/dev/null 2>&1; then launchctl bootout "gui/$(id -u)/$AUTOSTART_LABEL" >/dev/null 2>&1 || true; fi
    rm -f "$PLIST_FILE"
    echo "install-hook.sh: removed the launchd agent $AUTOSTART_LABEL."
  fi
  if [ -f "$UNIT_FILE" ]; then
    if command -v systemctl >/dev/null 2>&1; then systemctl --user disable "$AUTOSTART_NAME.service" >/dev/null 2>&1 || true; fi
    rm -f "$UNIT_FILE"
    if command -v systemctl >/dev/null 2>&1; then systemctl --user daemon-reload >/dev/null 2>&1 || true; fi
    echo "install-hook.sh: removed the systemd user service $AUTOSTART_NAME."
  fi
}

if [ "$AUTOSTART" = 1 ]; then register_autostart; else unregister_autostart; fi

# The ledger-cli command: the files of an attachment travel with ledger-cli attachments-upload and attachments-download
# (the instructions of the server say so), and a client PC has no other way to get that command: the jar is installed beside the
# hook, in the folder of its own version, and the command is a small script that runs it with the Java of this installation. It is
# written into ~/.local/bin (a folder that the PATH of the user has on most systems) or into the folder of --cli-bin. A file of that
# name that this installer did not write is kept as ledger-cli.backup. A directory of your own jars (--jars) that has no
# ledger-cli.jar installs no command.
CLI_MARKER='# Written by deploy/install-hook.sh'

# one word of a shell command, in single quotes (a single quote in it is written as '\'')
sh_word() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }

install_cli_command() {
  if [ ! -f "$JARS/ledger-cli.jar" ]; then
    echo "install-hook.sh: no ledger-cli.jar in $JARS: the ledger-cli command is not installed."
    return 0
  fi
  cli_dest="${XDG_DATA_HOME:-$HOME/.local/share}/veridger-cli/$INSTALL_TAG"
  mkdir -p "$cli_dest" "$CLI_BIN" || die "cannot create $cli_dest or $CLI_BIN for the ledger-cli command"
  cp -f "$JARS/ledger-cli.jar" "$cli_dest/ledger-cli.jar"
  chmod 0644 "$cli_dest/ledger-cli.jar"
  cli_file="$CLI_BIN/ledger-cli"
  if [ -e "$cli_file" ] && ! grep -q "^$CLI_MARKER" "$cli_file" 2>/dev/null; then
    mv -f "$cli_file" "$cli_file.backup" || die "cannot keep the file $cli_file as $cli_file.backup"
    echo "install-hook.sh: the file $cli_file was not written by this installer: kept as $cli_file.backup."
  fi
  {
    echo '#!/bin/sh'
    echo "$CLI_MARKER: runs the ledger-cli.jar of the installation $INSTALL_TAG with the Java of that installation. The next run of the installer replaces this file."
    printf 'exec %s -jar %s "$@"\n' "$(sh_word "$(absolute_java)")" "$(sh_word "$cli_dest/ledger-cli.jar")"
  } > "$cli_file" || die "cannot write the command $cli_file"
  chmod 0755 "$cli_file"
  echo "install-hook.sh: installed the ledger-cli command ($cli_file, which runs $cli_dest/ledger-cli.jar)."
  case ":$PATH:" in
    *":$CLI_BIN:"*) ;;
    *) echo "install-hook.sh: warning: $CLI_BIN is not on your PATH: add it to the PATH in your shell profile to run ledger-cli by its name." >&2 ;;
  esac
}

install_cli_command

# The command that is STORED in the configuration of a host
stored_command() {
  python3 - "$1" "$2" <<'PY'
import json, sys
path, client = sys.argv[1], sys.argv[2]
data = json.load(open(path, encoding="utf-8-sig"))
if client == "antigravity":
    entries = (data.get("veridger-host-attestation") or {}).get("PreToolUse")
else:
    entries = (data.get("hooks") or {}).get("PreToolUse")
for entry in entries or []:
    for h in (entry.get("hooks") or []):
        if "ledger-client-hook.jar" in str(h.get("command", "")):
            sys.stdout.write(h["command"])
            sys.exit(0)
sys.exit(1)
PY
}

# The smoke test runs that stored command, in the shell in which the host runs it, not Java directly: a stored command that its
# host cannot run fails here and not at the first write of the user. Codex runs it with the shell of the session (the shell of the
# user, bash or zsh, with -c; only a Codex without a session shell runs "$SHELL -lc", /bin/sh by default;
# openai/codex@ae78265f08244e7543e783f217a8b07102653208, codex-rs/shell-command/src/shell_detect.rs default_user_shell_from_path and
# codex-rs/hooks/src/engine/command_runner.rs build_command and default_shell_program; read 2026-12-01), Claude Code with "sh -c"
# on Linux and macOS (the hooks reference of Claude Code); Antigravity does not say which shell, and "sh -c" is used.
smoke_hook() {
  client=$1
  config=$2
  event=$3
  expected=$4
  # the hook signs with the host key of this PC (created by this first call): the token is
  # ala5.<version>.<author>.<tool>... and the author is the third part in unpadded base64url
  expected_part=$(printf '%s' "$expected" | base64 | tr -d '\n=' | tr '+/' '-_')
  stored=$(stored_command "$config" "$client") || die "$client: the configuration $config holds no command of the Veridger hook after the installation"
  host_shell=sh
  if [ "$client" = codex ] && [ -n "${SHELL:-}" ] && [ -x "$SHELL" ]; then host_shell=$SHELL; fi
  smoke=$(printf '%s' "$event" | "$host_shell" -c "$stored") \
    || die "$client smoke test failed: the command stored in $config did not run in $host_shell -c (the command: $stored)"
  case $smoke in
    *'"_hostAttestation":"ala5.'*'.'"$expected_part"'.'*) ;;
    *) die "$client smoke test did not sign _hostAttestation (the command stored in $config, run in $host_shell -c: $stored): $smoke" ;;
  esac
}

case ",$HOSTS," in
  *,codex,*) smoke_hook codex "$HOME/.codex/hooks.json" '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'codex:install-smoke' ;;
esac
case ",$HOSTS," in
  *,claude,*) smoke_hook claude "$HOME/.claude/settings.json" '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'claude:install-smoke' ;;
esac
case ",$HOSTS," in
  *,antigravity,*|*,gemini,*) smoke_hook antigravity "$HOME/.gemini/config/hooks.json" '{"conversationId":"install-smoke","toolCall":{"name":"mcp:veridger:ledger_whoami","args":{}}}' 'gemini:install-smoke' ;;
esac
echo "install-hook.sh: verified ($DEST/ledger-client-hook.jar)."
echo "install-hook.sh: next, print the host key of this PC for the MCP server name of your host and give it to the owner of the ledger,"
echo "  who registers it with host-key-register: \"$JAVA\" -jar \"$DEST/ledger-client-hook.jar\" host-key <server>"
echo "install-hook.sh: if you use Codex, run /hooks in Codex to review and trust the updated hook."
