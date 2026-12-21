#!/bin/sh
# deploy/install.sh: the installer of veridger for a Linux host (a Linux server). It stays thin on purpose: it runs
# only what Java cannot do (download signature- and SHA-256-verified release JARs when --jars is omitted, create the OS user, switch to it,
# install the least-privilege systemd updater unit, and enable/restart the systemd units) and delegates validation,
# directory setup, file modes, secrets (common, admin, mcp), tokens, driver registration, and schema setup to
# `java -jar ledger-cli.jar`.
# Documentation it follows: Spring Boot, "Installing Spring Boot Applications" (a systemd unit in /etc/systemd/system,
# `systemctl enable`): https://docs.spring.io/spring-boot/how-to/deployment/installing.html ; systemd.exec(5) and
# systemd.path(5) (sandboxing and least-privilege file-triggered self-update).
#
# Non-interactive usage (fully backward-compatible):
#   sudo deploy/install.sh --jars=<dir> --driver-jar=<file> --driver-class=<class> --owner-account=<account>
#     --app-account=<account> --jdbc-url=<url> [--java=<path>] [--name=<instance>] [--stdin]
#     [--pg-dump=<absolute path for automatic PostgreSQL schema updates>] [render-deploy options]
#
# One-stop convenience usage (when --jars is omitted it downloads the release of the pinned version, verifies the SSH signature
# of SHA256SUMS with the pinned release key and then the SHA-256 of every file, and installs nothing if either fails; it prompts
# for missing required values when running in an interactive terminal without --stdin):
#   sudo sh install.sh [--version=latest|v17.0.2] [--repo=jaeseongs95/veridger]
# The default version is the release this script belongs to; --version=latest takes the newest release and verifies it the same way.
#
# Passwords are never accepted on a command line: Java reads them hidden from the terminal or via --stdin.
# A re-run is an upgrade: jars, driver jar, and unit files are replaced while secrets, tokens, and data are preserved.
# A 1.x installation cannot be upgraded by this release (see the compatibility policy).
set -eu
umask 022
# Run as root: the programs (systemctl, curl, ssh-keygen, java without --java, ...) come from the system folders only, as
# sudo and systemd set them, whatever PATH the caller had, and temporary files go below the sticky /tmp, whatever TMPDIR was.
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH
TMPDIR=/tmp
export TMPDIR
JVM_OPTS=-Duser.timezone=UTC

NAME=
JAVA=
JARS=
VERSION=v17.0.2
VERSION_GIVEN=
REPO=jaeseongs95/veridger
DRIVER_JAR=
DRIVER_CLASS=
OWNER=
APP_ACCOUNT=
JDBC_URL=
STDIN=
PG_DUMP=${VERIDGER_PG_DUMP:-}
MCP_PORT_VAL=
ADMIN_PORT_VAL=
MCP_URL=
TMP_JARS=
DRIVER_STAGE=
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

die() { echo "install.sh: $*" >&2; exit 1; }
cleanup() { [ -z "$TMP_JARS" ] || rm -rf "$TMP_JARS"; [ -z "$DRIVER_STAGE" ] || rm -rf "$DRIVER_STAGE"; }
trap cleanup EXIT INT TERM
# runuser: a Java process cannot become another user, so commands that touch secrets run as the service user.
as_svc() { runuser -u "$SVC" -- "$JAVA" $JVM_OPTS -jar "$LIB/ledger-cli.jar" --ledger.secrets.instance="$NAME" "$@"; }

prompt_if_empty() {
  var_name=$1
  label=$2
  default_val=$3
  case "$var_name" in
    JDBC_URL) cur_val=$JDBC_URL ;;
    DRIVER_JAR) cur_val=$DRIVER_JAR ;;
    DRIVER_CLASS) cur_val=$DRIVER_CLASS ;;
    OWNER) cur_val=$OWNER ;;
    APP_ACCOUNT) cur_val=$APP_ACCOUNT ;;
    *) die "unknown prompt variable: $var_name" ;;
  esac
  [ -n "$cur_val" ] && return 0
  if [ -n "$STDIN" ] || [ ! -t 0 ]; then
    return 0
  fi
  if [ -n "$default_val" ]; then
    printf "%s [%s]: " "$label" "$default_val"
  else
    printf "%s: " "$label"
  fi
  IFS= read -r answer
  [ -n "$answer" ] || answer=$default_val
  case "$var_name" in
    JDBC_URL) JDBC_URL=$answer ;;
    DRIVER_JAR) DRIVER_JAR=$answer ;;
    DRIVER_CLASS) DRIVER_CLASS=$answer ;;
    OWNER) OWNER=$answer ;;
    APP_ACCOUNT) APP_ACCOUNT=$answer ;;
  esac
}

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
  actual=$(sha256sum < "$file_path" | awk '{print tolower($1)}')
  [ "$actual" = "$expected" ] || die "SHA-256 verification failed for $file_name"
}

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
  sig_dir=$(umask 077 && mktemp -d) || { echo "cannot create a temporary directory to verify the release signature"; return 1; }
  allowed_file=$sig_dir/allowed_signers
  printf 'veridger-release namespaces="veridger-release" %s\n' "$RELEASE_SIGNING_KEY" > "$allowed_file"
  if detail=$("$ssh_keygen" -Y verify -f "$allowed_file" -I veridger-release -n veridger-release -s "$sig_file" < "$sums_file" 2>&1); then
    rm -rf "$sig_dir"
    return 0
  fi
  rm -rf "$sig_dir"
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

download_release_jars() {
  command -v curl >/dev/null 2>&1 || die "curl is required when --jars is omitted"
  command -v sha256sum >/dev/null 2>&1 || die "sha256sum is required to verify downloaded release JARs"
  printf '%s\n' "$REPO" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' || die "invalid --repo value"
  if [ "$VERSION" = "latest" ]; then
    BASE_URL="https://github.com/$REPO/releases/latest/download"
  elif printf '%s\n' "$VERSION" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
    BASE_URL="https://github.com/$REPO/releases/download/$VERSION"
  else
    die "invalid --version tag (expected latest or vX.Y.Z)"
  fi
  TMP_JARS=$(umask 077 && mktemp -d) || die "cannot create the folder for downloaded release files"
  echo "install.sh: downloading Veridger release artifacts from $BASE_URL ..."
  curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/SHA256SUMS" -o "$TMP_JARS/SHA256SUMS" || die "failed to download SHA256SUMS from $BASE_URL"
  curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/SHA256SUMS.sig" -o "$TMP_JARS/SHA256SUMS.sig" || die "failed to download SHA256SUMS.sig from $BASE_URL: the release is not signed, and an unsigned release is not installed"
  reason=$(verify_release_signature "$TMP_JARS/SHA256SUMS" "$TMP_JARS/SHA256SUMS.sig") || die "$reason"
  release_tag=$(verify_release_version "$TMP_JARS/SHA256SUMS" "$VERSION") || die "$release_tag"
  echo "install.sh: the signature is valid for release $release_tag"
  for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/$asset" -o "$TMP_JARS/$asset" || die "failed to download $asset from $BASE_URL"
    verify_sha256_entry "$TMP_JARS/SHA256SUMS" "$TMP_JARS/$asset" "$asset"
  done
  # the signed SHA256SUMS says whether the release has the host updater: if it lists it, it has to be downloaded and to match
  if grep -Eq '^[0-9a-fA-F]{64}[[:space:]]+\*?veridger-updater\.sh[[:space:]]*$' "$TMP_JARS/SHA256SUMS"; then
    curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 "$BASE_URL/veridger-updater.sh" -o "$TMP_JARS/veridger-updater.sh" || die "failed to download veridger-updater.sh from $BASE_URL, which the signed SHA256SUMS lists"
    verify_sha256_entry "$TMP_JARS/SHA256SUMS" "$TMP_JARS/veridger-updater.sh" "veridger-updater.sh"
  fi
  JARS=$TMP_JARS
}

# check_no_symlink_ancestors <path> <label>: rejects a path when the item itself or any parent folder on its way is a symlink.
check_no_symlink_ancestors() {
  target=$1
  label=$2
  cur=$target
  while [ "${cur%/}" != "$cur" ] && [ "$cur" != "/" ]; do
    cur=${cur%/}
  done
  while [ -n "$cur" ] && [ "$cur" != "/" ] && [ "$cur" != "." ]; do
    [ ! -L "$cur" ] || die "$label crosses a symbolic link ($cur): give a real path without links"
    parent=$(dirname -- "$cur")
    while [ "${parent%/}" != "$parent" ] && [ "$parent" != "/" ]; do
      parent=${parent%/}
    done
    [ "$parent" != "$cur" ] || break
    cur=$parent
  done
  case $target in
    /*|[A-Za-z]:/*|[A-Za-z]:\\*) ;;
    *)
      cur=$PWD
      while [ -n "$cur" ] && [ "$cur" != "/" ] && [ "$cur" != "." ]; do
        [ ! -L "$cur" ] || die "$label crosses a symbolic link ($cur): give a real path without links"
        parent=$(dirname -- "$cur")
        [ "$parent" != "$cur" ] || break
        cur=$parent
      done
      ;;
  esac
}

# A directory of release files that was given with --jars is copied once, without following links, into a new folder that only
# root can open, and verified there: every jar and host updater that this script runs or installs comes from that copy, so
# nothing in a user-writable directory can replace a file between its check and its use. When the directory carries SHA256SUMS
# or its signature, both must be there, the signature must be valid, and the copies must match (removing them during staging is
# refused). A directory of jars that you built yourself has neither and is used from its staged copy.
stage_local_release() {
  check_no_symlink_ancestors "$JARS" "the jars directory"
  [ -d "$JARS" ] || die "the jars directory does not exist: $JARS"
  local_signed=0
  if [ -e "$JARS/SHA256SUMS" ] || [ -e "$JARS/SHA256SUMS.sig" ] || [ -L "$JARS/SHA256SUMS" ] || [ -L "$JARS/SHA256SUMS.sig" ]; then
    local_signed=1
  fi
  TMP_JARS=$(umask 077 && mktemp -d) || die "cannot create the folder for the copy of the release files"
  for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    [ ! -L "$JARS/$asset" ] && [ -f "$JARS/$asset" ] || die "$asset is missing or not a regular file in $JARS"
    cp -R -P -- "$JARS/$asset" "$TMP_JARS/$asset" || die "cannot copy $asset"
    [ ! -L "$TMP_JARS/$asset" ] && [ -f "$TMP_JARS/$asset" ] || die "$asset is not a regular file"
  done
  for opt in SHA256SUMS SHA256SUMS.sig; do
    if [ -e "$JARS/$opt" ] || [ -L "$JARS/$opt" ]; then
      [ ! -L "$JARS/$opt" ] && [ -f "$JARS/$opt" ] || die "$opt is not a regular file in $JARS"
      cp -R -P -- "$JARS/$opt" "$TMP_JARS/$opt" || die "cannot copy $opt"
      [ ! -L "$TMP_JARS/$opt" ] && [ -f "$TMP_JARS/$opt" ] || die "$opt is not a regular file"
    fi
  done
  updater_src=
  if [ -e "$JARS/veridger-updater.sh" ] || [ -L "$JARS/veridger-updater.sh" ]; then
    updater_src=$JARS/veridger-updater.sh
  elif [ -e "$SCRIPT_DIR/veridger-updater.sh" ] || [ -L "$SCRIPT_DIR/veridger-updater.sh" ]; then
    check_no_symlink_ancestors "$SCRIPT_DIR/veridger-updater.sh" "the host updater script"
    updater_src=$SCRIPT_DIR/veridger-updater.sh
  fi
  if [ -n "$updater_src" ]; then
    [ ! -L "$updater_src" ] && [ -f "$updater_src" ] || die "veridger-updater.sh is not a regular file"
    cp -R -P -- "$updater_src" "$TMP_JARS/veridger-updater.sh" || die "cannot copy veridger-updater.sh"
    [ ! -L "$TMP_JARS/veridger-updater.sh" ] && [ -f "$TMP_JARS/veridger-updater.sh" ] || die "veridger-updater.sh is not a regular file"
  fi
  if [ "$local_signed" = 1 ] || [ -e "$TMP_JARS/SHA256SUMS" ] || [ -e "$TMP_JARS/SHA256SUMS.sig" ]; then
    [ -f "$TMP_JARS/SHA256SUMS" ] || die "$JARS holds SHA256SUMS.sig but no SHA256SUMS"
    reason=$(verify_release_signature "$TMP_JARS/SHA256SUMS" "$TMP_JARS/SHA256SUMS.sig") || die "$reason"
    # without --version the directory may be of any release; with it, of that release only
    expected_tag=latest
    [ -z "$VERSION_GIVEN" ] || expected_tag=$VERSION
    release_tag=$(verify_release_version "$TMP_JARS/SHA256SUMS" "$expected_tag") || die "$release_tag"
    for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
      verify_sha256_entry "$TMP_JARS/SHA256SUMS" "$TMP_JARS/$asset" "$asset"
    done
    if [ -f "$TMP_JARS/veridger-updater.sh" ]; then
      verify_sha256_entry "$TMP_JARS/SHA256SUMS" "$TMP_JARS/veridger-updater.sh" "veridger-updater.sh"
    fi
  fi
  JARS=$TMP_JARS
}

# The JDBC driver is yours, and no signature of Veridger covers it. It is copied once, without following a link, into a new
# folder that only root can open, and every later step installs and reads that copy; its SHA-256 is printed so that you can
# compare it with the one its publisher gives.
stage_driver() {
  driver_name=${DRIVER_JAR##*/}
  case $driver_name in
    *.jar) ;;
    *) die "the JDBC driver jar has to be a file whose name ends in .jar" ;;
  esac
  case ${driver_name%.jar} in
    ''|*[!A-Za-z0-9._+-]*) die "the name of the JDBC driver jar has a character that is refused (letters, digits and . _ + - only)" ;;
  esac
  [ ! -L "$DRIVER_JAR" ] || die "the JDBC driver jar is a symbolic link: give the file itself"
  check_no_symlink_ancestors "$DRIVER_JAR" "the JDBC driver jar"
  [ -f "$DRIVER_JAR" ] || die "the JDBC driver jar is not a regular file"
  DRIVER_STAGE=$(umask 077 && mktemp -d) || die "cannot create the folder for the copy of the JDBC driver"
  # -R -P: a link or a special file that takes the place of the file is copied as what it is, never followed or read
  cp -R -P -- "$DRIVER_JAR" "$DRIVER_STAGE/$driver_name" || die "cannot copy the JDBC driver jar"
  [ ! -L "$DRIVER_STAGE/$driver_name" ] && [ -f "$DRIVER_STAGE/$driver_name" ] || die "the JDBC driver jar is not a regular file"
  driver_sha256=$(sha256sum < "$DRIVER_STAGE/$driver_name" | awk '{print tolower($1)}')
  [ -n "$driver_sha256" ] || die "cannot compute the SHA-256 of the JDBC driver jar"
  echo "install.sh: the JDBC driver $driver_name that is installed has SHA-256 $driver_sha256. Check that it is the one its publisher gives."
  DRIVER_JAR=$DRIVER_STAGE/$driver_name
}

for arg in "$@"; do
  shift
  case $arg in
    --name=*) NAME=${arg#*=}; set -- "$@" "$arg" ;;
    --java=*) JAVA=${arg#*=} ;;
    --jars=*) JARS=${arg#*=} ;;
    --version=*) VERSION=${arg#*=}; VERSION_GIVEN=1 ;;
    --repo=*) REPO=${arg#*=} ;;
    --driver-jar=*) DRIVER_JAR=${arg#*=} ;;
    --driver-class=*) DRIVER_CLASS=${arg#*=} ;;
    --owner-account=*) OWNER=${arg#*=} ;;
    --app-account=*) APP_ACCOUNT=${arg#*=}; set -- "$@" "$arg" ;;
    --jdbc-url=*) JDBC_URL=${arg#*=}; set -- "$@" "$arg" ;;
    --pg-dump=*) PG_DUMP=${arg#*=} ;;
    --mcp-port=*) MCP_PORT_VAL=${arg#*=}; MCP_URL=" --url=http://127.0.0.1:${arg#*=}/mcp"; set -- "$@" "$arg" ;;
    --admin-port=*) ADMIN_PORT_VAL=${arg#*=}; set -- "$@" "$arg" ;;
    --stdin) STDIN=--stdin ;;
    *) set -- "$@" "$arg" ;;
  esac
done

printf '%s\n' "$REPO" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' || die "invalid --repo value"
[ -n "$JAVA" ] || JAVA=$(command -v java) || die "java is not installed: give --java=<path> of a Java 25 runtime"
if [ -n "$JARS" ]; then stage_local_release; else download_release_jars; fi

if [ -t 0 ] && [ -z "$STDIN" ]; then
  prompt_if_empty JDBC_URL "JDBC URL (e.g. jdbc:postgresql://127.0.0.1:5432/veridger)" ""
  prompt_if_empty DRIVER_JAR "Path to JDBC driver JAR" ""
  prompt_if_empty DRIVER_CLASS "JDBC driver class" "org.postgresql.Driver"
  prompt_if_empty OWNER "Database DDL owner account" "ledger_owner"
  prompt_if_empty APP_ACCOUNT "Database application account" "ledger_app"
  case " $* " in
    *" --jdbc-url="*) ;;
    *) [ -n "$JDBC_URL" ] && set -- "$@" "--jdbc-url=$JDBC_URL" ;;
  esac
  case " $* " in
    *" --app-account="*) ;;
    *) [ -n "$APP_ACCOUNT" ] && set -- "$@" "--app-account=$APP_ACCOUNT" ;;
  esac
fi

for v in "$JARS" "$DRIVER_JAR" "$DRIVER_CLASS" "$OWNER" "$APP_ACCOUNT"; do
  [ -n "$v" ] || die "an option is missing: see the header of this file"
done
stage_driver

if [ -z "$NAME" ]; then
  NAME=$("$JAVA" $JVM_OPTS -jar "$JARS/ledger-cli.jar" --ledger.secrets.home=/nonexistent install-default instance-name) || die "install-default instance-name failed"
  case $NAME in
    ''|[!a-z]*|*[!a-z0-9-]*|*-|????????????????????????*) die "the install default instance-name is not an instance name" ;;
  esac
fi
[ -n "$MCP_PORT_VAL" ] || MCP_PORT_VAL=$("$JAVA" $JVM_OPTS -jar "$JARS/ledger-cli.jar" --ledger.secrets.home=/nonexistent install-default mcp-port) || die "install-default mcp-port failed"
[ -n "$ADMIN_PORT_VAL" ] || ADMIN_PORT_VAL=$("$JAVA" $JVM_OPTS -jar "$JARS/ledger-cli.jar" --ledger.secrets.home=/nonexistent install-default admin-port) || die "install-default admin-port failed"

SVC=$NAME
ADMIN=$NAME-admin
UPDATER=$NAME-updater
LIB=/opt/$NAME
ETC=/etc/$NAME

"$JAVA" $JVM_OPTS -jar "$JARS/ledger-cli.jar" --ledger.secrets.home=/nonexistent render-deploy --check --java="$JAVA" "$@"

# Stop any running instance services before prepare-host modifies binaries/directories on upgrades.
systemctl stop "$SVC" "$ADMIN" >/dev/null 2>&1 || true
# useradd: Java has no API to create an operating system user. Status 9 is "name in use": the user of an earlier run stays.
useradd --system --user-group --no-create-home --shell /usr/sbin/nologin "$SVC" || [ $? = 9 ]
# runuser: the service user must be able to execute Java; check right after creating the user and before creating anything else.
runuser -u "$SVC" -- "$JAVA" -version >/dev/null 2>&1 || die "the service user $SVC cannot run $JAVA: use a Java 25 runtime outside the home directories that every account can read and execute"
"$JAVA" $JVM_OPTS -jar "$JARS/ledger-cli.jar" --ledger.secrets.home=/nonexistent prepare-host --jars="$JARS" --driver-jar="$DRIVER_JAR" --java="$JAVA" "$@"

# Record root-owned installed version floor for the host updater. The host updater needs python3 itself, so an installation
# with the updater stops when python3 is missing or the version of the jar cannot be read: an updater without a floor would
# take an older release.
if [ -f "$JARS/veridger-updater.sh" ]; then
  command -v python3 >/dev/null 2>&1 || die "python3 is required for the host updater: install python3, or install without veridger-updater.sh"
  INSTALLED_VER=$(python3 - "$LIB/ledger-cli.jar" <<'PY'
import re, sys, zipfile
with zipfile.ZipFile(sys.argv[1], "r") as zf:
    for line in zf.read("META-INF/MANIFEST.MF").decode("utf-8").splitlines():
        found = re.match(r"Implementation-Version:\s*([0-9]+\.[0-9]+\.[0-9]+)", line)
        if found:
            print(found.group(1))
            break
PY
) || die "the version of $LIB/ledger-cli.jar could not be read"
  printf '%s\n' "$INSTALLED_VER" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' \
    || die "$LIB/ledger-cli.jar names no version X.Y.Z in its manifest (Implementation-Version)"
  printf '%s\n' "$INSTALLED_VER" > "$LIB/.installed-version.new"
  chown root:root "$LIB/.installed-version.new"
  chmod 0644 "$LIB/.installed-version.new"
  mv -f "$LIB/.installed-version.new" "$LIB/.installed-version"
fi

as_svc secret-set ledger.jdbc.password --if-absent $STDIN
as_svc token-generate ledger.admin.token --print
as_svc token-generate ledger.mcp.token --print --copy-to=ledger.admin.agent-token
as_svc driver-register --jar="$ETC/drivers/${DRIVER_JAR##*/}" --class="$DRIVER_CLASS"
"$JAVA" $JVM_OPTS -jar "$LIB/ledger-cli.jar" host-update init-attachment-key --etc="$ETC" --service-account="$SVC"
if [ -n "$PG_DUMP" ]; then
  [ "$DRIVER_CLASS" = org.postgresql.Driver ] || die "automatic schema updates require org.postgresql.Driver"
  "$JAVA" $JVM_OPTS -jar "$LIB/ledger-cli.jar" host-update provision --lib="$LIB" --etc="$ETC" --driver-jar="$DRIVER_JAR" --pg-dump="$PG_DUMP" --owner-account="$OWNER" --jdbc-url="$JDBC_URL" --app-account="$APP_ACCOUNT" $STDIN
  as_svc setup --owner-account="$OWNER" --app-account="$APP_ACCOUNT" --stdin < "$LIB/schema-update/owner-password"
else
  as_svc setup --owner-account="$OWNER" --app-account="$APP_ACCOUNT" $STDIN
fi

# Install least-privilege host updater triggered by /etc/$NAME/update/request.properties (Admin Web Update button).
# The updater was already staged into the root-only $JARS directory and verified when signed.
UPDATER_SRC=
if [ -f "$JARS/veridger-updater.sh" ]; then
  UPDATER_SRC="$JARS/veridger-updater.sh"
fi
if [ -n "$UPDATER_SRC" ]; then
  [ ! -L "$ETC" ] && [ ! -L "$ETC/update" ] || die "refused symbolic link at $ETC/update"
  install -m 0755 -o root -g root "$UPDATER_SRC" "$LIB/veridger-updater.sh"
  install -d -m 0700 -o "$SVC" -g "$SVC" "$ETC/update"
  systemd_quote() {
    printf '"%s"' "$(printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/%/%%/g' -e 's/\$/$$/g')"
  }
  # the updater may back up the database for 4 hours and migrate it for 2 (the limits of host-update): systemd must not end it
  # before, or the rollback of the updater never runs
  cat > "/etc/systemd/system/$UPDATER.service" <<EOF
[Unit]
Description=$NAME host updater with SHA-256 verification
After=network-online.target

[Service]
Type=oneshot
TimeoutStartSec=7h
ExecStart=$(systemd_quote "$LIB/veridger-updater.sh") --name=$NAME --mcp-port=$MCP_PORT_VAL --admin-port=$ADMIN_PORT_VAL --repo=$REPO $(systemd_quote "--java=$JAVA")
EOF
  cat > "/etc/systemd/system/$UPDATER.path" <<EOF
[Unit]
Description=Watch $ETC/update/request.properties for Admin Web updates

[Path]
PathExists=$ETC/update/request.properties
Unit=$UPDATER.service

[Install]
WantedBy=multi-user.target
EOF
  if [ -n "$PG_DUMP" ]; then
    install -m 0644 -o root -g root /dev/null "$LIB/.schema-updates"
  fi
elif [ -n "$PG_DUMP" ]; then
  die "host updater script is required for automatic schema updates"
fi

# systemctl: the service manager of the host, Java does not talk to it.
systemctl daemon-reload
systemctl enable "$SVC" "$ADMIN"
[ -f "/etc/systemd/system/$UPDATER.path" ] && systemctl enable --now "$UPDATER.path"
systemctl restart "$SVC" "$ADMIN"
echo "install.sh: done. Check the MCP server (it listens on 127.0.0.1) as the service user, which alone reads its token: runuser -u $SVC -- $JAVA $JVM_OPTS -jar $LIB/ledger-cli.jar --ledger.secrets.instance=$NAME mcp-check$MCP_URL"
