#!/bin/sh
# deploy/veridger-updater.sh: least-privilege Linux host updater invoked by systemd <name>-updater.path when
# ledger-admin-web stages release JARs and writes /etc/<name>/update/request.properties.
# Security model: never trusts SHA256SUMS from the service-user-writable update directory, never runs chown on
# service-writable paths, uses FD-pinned O_NOFOLLOW directory operations (eliminating symlink/FIFO/TOCTOU races),
# enforces a monotonic version floor against root-owned /opt/<name>/.installed-version, copies staged JARs into a
# root-owned 0700 temp directory before fetching authoritative SHA256SUMS and its SSH signature over HTTPS-only redirects
# from the pinned repository, verifying the signature with the pinned release key and then every digest. Schema updates require a private host configuration and a database backup.
# Automatic JAR rollback is available up to the point where a database migration begins.
set -eu
umask 022
# Run as root: the programs (systemctl, curl, ssh-keygen, java without --java, ...) come from the system folders only, as
# sudo and systemd set them, whatever PATH the caller had, and temporary files go below the sticky /tmp, whatever TMPDIR was.
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH
TMPDIR=/tmp
export TMPDIR

NAME=veridger
MCP_PORT=8765
ADMIN_PORT=8865
REPO=jaeseongs95/veridger
JAVA=java
HEALTH_CEILING=600
HEALTH_FAILURE=

for arg in "$@"; do
  case $arg in
    --name=*) NAME=${arg#*=} ;;
    --mcp-port=*) MCP_PORT=${arg#*=} ;;
    --admin-port=*) ADMIN_PORT=${arg#*=} ;;
    --repo=*) REPO=${arg#*=} ;;
    --java=*) JAVA=${arg#*=} ;;
    --health-ceiling=*) HEALTH_CEILING=${arg#*=} ;;
    *) echo "veridger-updater.sh: unknown option $arg" >&2; exit 1 ;;
  esac
done

case $NAME in
  ''|[!a-z]*|*[!a-z0-9-]*|*-|????????????????????????*) echo "veridger-updater.sh: invalid instance name" >&2; exit 1 ;;
esac
printf '%s\n' "$MCP_PORT" | grep -Eq '^[0-9]+$' || { echo "veridger-updater.sh: invalid mcp-port" >&2; exit 1; }
printf '%s\n' "$ADMIN_PORT" | grep -Eq '^[0-9]+$' || { echo "veridger-updater.sh: invalid admin-port" >&2; exit 1; }
printf '%s\n' "$HEALTH_CEILING" | grep -Eq '^[0-9]+$' || { echo "veridger-updater.sh: invalid health-ceiling" >&2; exit 1; }
printf '%s\n' "$REPO" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' || { echo "veridger-updater.sh: invalid repo" >&2; exit 1; }

LIB=/opt/$NAME
ETC=/etc/$NAME
UPD_DIR=$ETC/update
SVC=$NAME
ADMIN=$NAME-admin

if [ ! -L "$ETC" ] && [ ! -L "$UPD_DIR" ] && [ ! -L "$UPD_DIR/request.properties" ]; then
  :
else
  echo "veridger-updater.sh: refused symbolic link in update path" >&2
  exit 1
fi
[ -f "$UPD_DIR/request.properties" ] || exit 0
exec 9>"$LIB/.host-update.lock"
flock -n 9 || exit 0

WORK=$(mktemp -d /var/tmp/veridger-update.XXXXXXXX)
chmod 0700 "$WORK"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# FD-pinned operations inside service-writable /etc/<name>/update (O_DIRECTORY|O_NOFOLLOW, O_NONBLOCK, S_ISREG).
fd_op() {
  python3 - "$ETC" "$@" <<'PY'
import contextlib, errno, os, re, secrets, stat, sys, zipfile

etc_path = sys.argv[1]
op = sys.argv[2]

def open_dir(parent_fd, name):
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    return os.open(name, flags, dir_fd=parent_fd)

def open_update_dir():
    etc_fd = os.open(etc_path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        return open_dir(etc_fd, "update")
    finally:
        os.close(etc_fd)

def copy_regular(dir_fd, name, dest_path, max_bytes):
    fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=dir_fd)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise OSError(errno.EINVAL, f"non-regular file: {name}")
        if st.st_size > max_bytes:
            raise OSError(errno.EFBIG, f"file exceeds size cap: {name}")
        total = 0
        with os.fdopen(fd, "rb") as src, open(dest_path, "wb") as dst:
            fd = -1
            while True:
                chunk = src.read(65536)
                if not chunk:
                    break
                total += len(chunk)
                if total > max_bytes:
                    raise OSError(errno.EFBIG, f"file exceeded size cap while reading: {name}")
                dst.write(chunk)
        os.chmod(dest_path, 0o600)
    finally:
        if fd >= 0:
            os.close(fd)

if op == "copy-request":
    dest = sys.argv[3]
    upd_fd = open_update_dir()
    try:
        copy_regular(upd_fd, "request.properties", dest, 65536)
    finally:
        os.close(upd_fd)
elif op == "copy-staged":
    jar_name, dest = sys.argv[3], sys.argv[4]
    upd_fd = open_update_dir()
    try:
        staged_fd = open_dir(upd_fd, "staged")
        try:
            copy_regular(staged_fd, jar_name, dest, 256 * 1024 * 1024)
        finally:
            os.close(staged_fd)
    finally:
        os.close(upd_fd)
elif op == "write-status":
    payload = sys.argv[3].encode("utf-8")
    upd_fd = open_update_dir()
    try:
        tmp_name = f".status.{os.getpid()}.{secrets.token_hex(6)}.tmp"
        fd = os.open(tmp_name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o644, dir_fd=upd_fd)
        try:
            os.fchmod(fd, 0o644)
            with os.fdopen(fd, "wb") as out:
                fd = -1
                out.write(payload)
                out.flush()
                os.fsync(out.fileno())
            os.replace(tmp_name, "status.properties", src_dir_fd=upd_fd, dst_dir_fd=upd_fd)
        except Exception:
            if fd >= 0:
                os.close(fd)
            # the temporary file is gone when os.replace moved it before the failure
            with contextlib.suppress(FileNotFoundError):
                os.unlink(tmp_name, dir_fd=upd_fd)
            raise
    finally:
        os.close(upd_fd)
elif op == "unlink-request":
    upd_fd = open_update_dir()
    try:
        try:
            os.unlink("request.properties", dir_fd=upd_fd)
        except FileNotFoundError:
            pass
    finally:
        os.close(upd_fd)
elif op == "clean-staged":
    upd_fd = open_update_dir()
    try:
        try:
            staged_fd = open_dir(upd_fd, "staged")
        except FileNotFoundError:
            sys.exit(0)
        try:
            for name in sys.argv[3:]:
                try:
                    os.unlink(name, dir_fd=staged_fd)
                except FileNotFoundError:
                    pass
        finally:
            os.close(staged_fd)
    finally:
        os.close(upd_fd)
elif op == "installed-version":
    # the version of the installation, from .installed-version, else from the manifest of an installed jar; nothing when the
    # folder holds none of them. A version file that names no version X.Y.Z, or a jar whose manifest cannot be read, is an
    # error (exit 3): the version is the floor that keeps an older release out, and no unknown floor lets one in.
    lib_dir = sys.argv[3]
    vf = os.path.join(lib_dir, ".installed-version")
    if os.path.isfile(vf) and not os.path.islink(vf):
        raw = open(vf, "r", encoding="utf-8").read().strip()
        if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", raw):
            print(f"veridger-updater.sh: {vf} names no version X.Y.Z", file=sys.stderr)
            sys.exit(3)
        print(raw)
        sys.exit(0)
    for jar in ("ledger-admin-web.jar", "ledger-cli.jar"):
        jp = os.path.join(lib_dir, jar)
        if os.path.isfile(jp) and not os.path.islink(jp):
            try:
                with zipfile.ZipFile(jp, "r") as zf:
                    names = zf.namelist()
                    mf = zf.read("META-INF/MANIFEST.MF").decode("utf-8") if "META-INF/MANIFEST.MF" in names else ""
            except (OSError, EOFError, zipfile.BadZipFile, UnicodeDecodeError) as unreadable:
                print(f"veridger-updater.sh: the version of {jp} could not be read: {unreadable}", file=sys.stderr)
                sys.exit(3)
            for line in mf.splitlines():
                found = re.match(r"Implementation-Version:\s*([0-9]+\.[0-9]+\.[0-9]+)", line)
                if found:
                    print(found.group(1))
                    sys.exit(0)
elif op == "check-newer":
    installed, target = sys.argv[3], sys.argv[4]
    def parse_ver(v):
        parts = v.lstrip("v").split("-")[0].split(".")
        return tuple(int(p) for p in parts[:3])
    if parse_ver(target) <= parse_ver(installed):
        sys.exit(1)
else:
    sys.exit(2)
PY
}

safe_remove_request() {
  fd_op unlink-request >/dev/null 2>&1 || true
}

write_status() {
  st=$1
  ver=$2
  raw_msg=$3
  msg=$(printf '%s' "$raw_msg" | tr '\r\n' '  ' | sed 's/\\/\\\\/g')
  now=$(date -u +"%Y-%m-%dT%H:%M:%SZ")
  payload=$(printf 'state=%s\ntargetVersion=%s\nupdatedAt=%s\ndetail=%s\n' "$st" "$ver" "$now" "$msg")
  fd_op write-status "$payload"
}

fail_and_cleanup() {
  ver=$1
  msg=$2
  write_status "FAILED" "$ver" "$msg" || true
  safe_remove_request
  exit 1
}

command -v python3 >/dev/null 2>&1 || { echo "veridger-updater.sh: python3 is required for FD-pinned safe file operations" >&2; exit 1; }
command -v curl >/dev/null 2>&1 || fail_and_cleanup "" "curl is required on the host for HTTPS SHA256SUMS and /healthz verification"
command -v sha256sum >/dev/null 2>&1 || fail_and_cleanup "" "sha256sum is required on the host"

REQ_COPY="$WORK/request.properties"
fd_op copy-request "$REQ_COPY" || fail_and_cleanup "" "refused unsafe or missing request.properties"

TARGET_VER=$(awk -F= '$1=="targetVersion"{print $2; exit}' "$REQ_COPY" | tr -d '\r')
if ! printf '%s\n' "$TARGET_VER" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$'; then
  fail_and_cleanup "" "invalid targetVersion in request.properties"
fi

RECOVERY="$LIB/.schema-update-in-progress"
if [ -e "$RECOVERY" ]; then
  write_status "RECOVERY_REQUIRED" "$TARGET_VER" "Resolve the previous schema update using $RECOVERY before retrying" || true
  safe_remove_request
  exit 1
fi

# Enforce monotonic version floor against root-owned installed version (blocks downgrade/rollback attacks).
# A version that cannot be read stops the update; a folder without any version (no file, no jar) has no floor.
INSTALLED_VER=$(fd_op installed-version "$LIB") \
  || fail_and_cleanup "$TARGET_VER" "the installed version could not be read (see the log of the updater)"
if [ -n "$INSTALLED_VER" ]; then
  fd_op check-newer "$INSTALLED_VER" "$TARGET_VER" \
    || fail_and_cleanup "$TARGET_VER" "targetVersion $TARGET_VER must be newer than installed version $INSTALLED_VER"
fi

# The public key that signs the releases of Veridger (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk). The
# private key is a secret of the release workflow and is in no repository. Every installer and updater pins this one key
# and nothing can replace it: no option, no environment variable.
RELEASE_SIGNING_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

# verify_release_signature <SHA256SUMS> <SHA256SUMS.sig>: succeeds only when the file is signed by the release key in the
# namespace veridger-release. Otherwise it prints the reason and returns 1: no signature, a damaged or forged one, the
# signature of another key or namespace, a changed SHA256SUMS, or no ssh-keygen all fail. Nothing is installed after a failure.
# ssh-keygen is taken from /usr/bin or /bin only, never from the PATH, because this script runs with the rights of root.
verify_release_signature() {
  sums_file=$1
  sig_file=$2
  ssh_keygen=
  for candidate in /usr/bin/ssh-keygen /bin/ssh-keygen; do
    if [ -x "$candidate" ]; then ssh_keygen=$candidate; break; fi
  done
  [ -n "$ssh_keygen" ] || { echo "ssh-keygen (OpenSSH 8.0 or newer) was not found in /usr/bin or /bin: it is required to verify the release signature"; return 1; }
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

# Fetch authoritative SHA256SUMS and its signature directly over HTTPS-only redirects from the root-pinned GitHub repository;
# nothing of SHA256SUMS is used before the signature is verified with the pinned release key.
SUMS_URL="https://github.com/$REPO/releases/download/v$TARGET_VER/SHA256SUMS"
curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 --max-time 20 "$SUMS_URL" -o "$WORK/SHA256SUMS" \
  || fail_and_cleanup "$TARGET_VER" "failed to fetch authoritative SHA256SUMS over HTTPS"
curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 --max-time 20 "$SUMS_URL.sig" -o "$WORK/SHA256SUMS.sig" \
  || fail_and_cleanup "$TARGET_VER" "the release is not signed: failed to fetch SHA256SUMS.sig over HTTPS"
reason=$(verify_release_signature "$WORK/SHA256SUMS" "$WORK/SHA256SUMS.sig") || fail_and_cleanup "$TARGET_VER" "$reason"
# the signed SHA256SUMS has to be the one of the requested release: signed files of an older release do not do
reason=$(verify_release_version "$WORK/SHA256SUMS" "v$TARGET_VER") || fail_and_cleanup "$TARGET_VER" "$reason"

lookup_manifest_hash() {
  jar_name=$1
  awk -v target="$jar_name" '
    { sub(/\r$/, "") }
    NF == 2 && $0 ~ /^[0-9a-fA-F]+[[:space:]]+\*?[^[:space:]\/\\]+$/ && length($1) == 64 {
      file_name = $2; sub(/^\*/, "", file_name);
      if (file_name == target) { count++; val = tolower($1) }
    }
    END { if (count == 1) print val }
  ' "$WORK/SHA256SUMS"
}

# Copy each staged JAR into the root-owned 0700 work directory via FD-pinned O_NOFOLLOW open, then verify SHA-256.
for jar in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
  fd_op copy-staged "$jar" "$WORK/$jar" || fail_and_cleanup "$TARGET_VER" "missing, oversized, or unsafe staged jar: $jar"
  manifest_hash=$(lookup_manifest_hash "$jar")
  [ -n "$manifest_hash" ] || fail_and_cleanup "$TARGET_VER" "SHA256SUMS missing entry for $jar"
  req_hash=$(awk -F= -v k="sha256.$jar" '$1==k{print tolower($2); exit}' "$REQ_COPY" | tr -d '\r')
  actual=$(sha256sum "$WORK/$jar" | awk '{print tolower($1)}')
  [ -n "$req_hash" ] && [ "$actual" = "$req_hash" ] && [ "$actual" = "$manifest_hash" ] \
    || fail_and_cleanup "$TARGET_VER" "SHA-256 mismatch for $jar"
done

BACKUP="$LIB/backup-$(date -u +%Y%m%dT%H%M%SZ)"
# --- begin schema preflight ---
format_preflight_failure() {
  err_file=$1
  detail=
  if [ -s "$err_file" ]; then
    detail=$(LC_ALL=C tr '\000-\011\013-\037\177' ' ' < "$err_file" | awk '
      {
        gsub(/^[ \t]+|[ \t]+$/, "")
        if ($0 == "" || $0 == "host-update:") next
        if (first == "") first = $0
        if (pref == "" && index($0, "host-update: ") == 1) {
          candidate = substr($0, 14)
          gsub(/^[ \t]+|[ \t]+$/, "", candidate)
          if (candidate != "") pref = candidate
        }
      }
      END {
        out = (pref != "" ? pref : first)
        if (length(out) > 200) out = substr(out, 1, 200)
        printf "%s", out
      }
    ' 2>/dev/null || true)
  fi
  if [ -n "$detail" ]; then
    printf 'Schema preflight failed: %s' "$detail"
  else
    printf '%s' "Schema preflight failed; see the host updater log"
  fi
}

run_schema_preflight() {
  plan_err="$WORK/plan.err"
  : > "$plan_err"
  if PLAN=$("$JAVA" -jar "$LIB/ledger-cli.jar" host-update plan --lib="$LIB" --candidate="$WORK" --etc="$ETC" 2>"$plan_err"); then
    [ -s "$plan_err" ] && cat "$plan_err" >&2 || true
    return 0
  fi
  [ -s "$plan_err" ] && cat "$plan_err" >&2 || true
  PREFLIGHT_FAILURE=$(format_preflight_failure "$plan_err")
  return 1
}
# --- end schema preflight ---
PREFLIGHT_FAILURE=
PLAN=
run_schema_preflight || fail_and_cleanup "$TARGET_VER" "$PREFLIGHT_FAILURE"
case "$PLAN" in
  MIGRATE|JARS_ONLY) ;;
  *) fail_and_cleanup "$TARGET_VER" "Invalid schema update plan" ;;
esac
BACKUP=$(mktemp -d "$BACKUP.XXXXXXXX")
for jar in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
  cp -p "$LIB/$jar" "$BACKUP/$jar" || fail_and_cleanup "$TARGET_VER" "Failed to back up $jar"
done

SCHEMA_STARTED=false
rollback() {
  reason=$1
  if [ "$SCHEMA_STARTED" = true ]; then
    systemctl stop "$SVC" "$ADMIN" || true
    write_status "RECOVERY_REQUIRED" "$TARGET_VER" "$reason; database backup and logs: $BACKUP" || true
    safe_remove_request
    exit 1
  fi
  for jar in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    if [ -f "$BACKUP/$jar" ]; then
      install -m 0644 -o root -g root "$BACKUP/$jar" "$LIB/$jar.new" || true
      mv -f "$LIB/$jar.new" "$LIB/$jar" || true
    fi
  done
  systemctl restart "$SVC" "$ADMIN" || true
  rm -f "$RECOVERY"
  write_status "ROLLED_BACK" "$TARGET_VER" "$reason" || true
  safe_remove_request
  exit 1
}

if [ "$PLAN" = MIGRATE ]; then
  # the backup and the migration are run by the ledger-cli.jar of the installation, which may be of an older release: each has
  # a time limit of its own here, a quarter of an hour above the limit of its database command (4 and 2 hours)
  command -v timeout >/dev/null 2>&1 || fail_and_cleanup "$TARGET_VER" "timeout (coreutils) is required on the host for the schema update"
  if ! systemctl stop "$SVC" "$ADMIN"; then
    systemctl start "$SVC" "$ADMIN" || true
    fail_and_cleanup "$TARGET_VER" "Failed to stop both services before the schema update"
  fi
  if ! timeout --kill-after=30 15300 "$JAVA" -jar "$BACKUP/ledger-cli.jar" host-update backup --lib="$LIB" --backup="$BACKUP"; then
    systemctl start "$SVC" "$ADMIN" || true
    fail_and_cleanup "$TARGET_VER" "Database backup failed; see $BACKUP/backup.log"
  fi
  (umask 077; printf 'target=%s\nbackup=%s\n' "$TARGET_VER" "$BACKUP" > "$RECOVERY") \
    || rollback "Failed to write the schema recovery marker"
fi

for jar in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
  install -m 0644 -o root -g root "$WORK/$jar" "$LIB/$jar.new" || rollback "failed to stage $jar into $LIB"
  mv -f "$LIB/$jar.new" "$LIB/$jar" || rollback "failed to replace $jar"
done

if [ "$PLAN" = MIGRATE ]; then
  SCHEMA_STARTED=true
  timeout --kill-after=30 8100 "$JAVA" -jar "$BACKUP/ledger-cli.jar" host-update migrate --lib="$LIB" --candidate="$LIB" --backup="$BACKUP" \
    || rollback "Database migration failed"
fi

systemctl restart "$SVC" "$ADMIN" || rollback "systemctl restart failed"

# --- begin service start wait: the services get the time their start really takes --------------------------------------
# A start is not judged by a fixed number of seconds: how long a JVM takes depends on the host (on two vCPUs the two
# services that start together took 30 to 40 seconds). The updater waits for /healthz to return UP for as long as
# systemd says the unit is starting or running, and gives up at once when the unit is not (it failed, it stopped, or it
# crashed and waits for its restart). Only a service that keeps running without ever answering is given up on, at the
# ceiling: the ceiling keeps the updater from waiting for ever, it is not the time a start may take. 600 seconds is some
# fifteen times the longest start measured (about 40 seconds on two CPUs with both services starting together), and the two
# waits together (MCP, then Admin) stay below the 30 minutes that the updater unit gets (TimeoutStartSec in install.sh).
# The first line of the loop is the answer of /healthz: a service that is up is never held back by the checks below it.
unit_property() {
  systemctl show -p "$2" "$1" 2>/dev/null | sed -n "s/^$2=//p" | head -n 1
}

# wait_for_health <unit> <port> <label>: returns 0 when /healthz returns UP; returns 1 and sets HEALTH_FAILURE otherwise.
wait_for_health() {
  unit=$1
  port=$2
  label=$3
  restarts_at_start=$(unit_property "$unit" NRestarts)
  restarts_at_start=${restarts_at_start:-0}
  waited=0
  while :; do
    body=$(curl --noproxy '*' -fsS --max-time 2 "http://127.0.0.1:$port/healthz" 2>/dev/null || true)
    case $body in
      *'"status":"UP"'*) return 0 ;;
    esac
    state=$(unit_property "$unit" ActiveState)
    substate=$(unit_property "$unit" SubState)
    restarts=$(unit_property "$unit" NRestarts)
    restarts=${restarts:-0}
    case $state in
      active|activating) ;;
      *)
        HEALTH_FAILURE="$label service $unit is ${state:-unknown} (${substate:-unknown}); /healthz did not return UP"
        return 1 ;;
    esac
    case $substate in
      auto-restart*)
        HEALTH_FAILURE="$label service $unit crashed and waits for its restart ($substate); /healthz did not return UP"
        return 1 ;;
    esac
    if [ "$restarts" -gt "$restarts_at_start" ]; then
      HEALTH_FAILURE="$label service $unit was restarted by systemd after a crash ($restarts_at_start to $restarts restarts); /healthz did not return UP"
      return 1
    fi
    if [ "$waited" -ge "$HEALTH_CEILING" ]; then
      HEALTH_FAILURE="$label service $unit is still running but /healthz did not return UP within the ${HEALTH_CEILING}s safety ceiling"
      return 1
    fi
    waited=$((waited + 1))
    sleep 1
  done
}
# --- end service start wait ------------------------------------------------------------------------------------------------

wait_for_health "$SVC" "$MCP_PORT" MCP || rollback "$HEALTH_FAILURE"
wait_for_health "$ADMIN" "$ADMIN_PORT" Admin || rollback "$HEALTH_FAILURE"

printf '%s\n' "$TARGET_VER" > "$WORK/.installed-version" || rollback "Failed to write the installed version"
install -m 0644 -o root -g root "$WORK/.installed-version" "$LIB/.installed-version.new" || rollback "Failed to stage the installed version"
mv -f "$LIB/.installed-version.new" "$LIB/.installed-version" || rollback "Failed to record the installed version"
rm -f "$RECOVERY"

write_status "SUCCEEDED" "$TARGET_VER" "Updated and verified both /healthz endpoints" || true
safe_remove_request
fd_op clean-staged ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar SHA256SUMS >/dev/null 2>&1 || true
exit 0
