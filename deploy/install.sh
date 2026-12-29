#!/bin/sh
# deploy/install.sh: thin pre-jar bootstrap for Veridger server installation on Linux.
# Uses native system tools only: resolves Java, optionally downloads the release over HTTPS,
# verifies the Ed25519 SSH signature on SHA256SUMS with the pinned release key, verifies line 1
# ("# veridger-release vX.Y.Z"), stages files into a private mode-0700 directory without following
# symbolic links, re-verifies SHA-256 inside the protected directory, and hands off execution to
# ledger-server-tool.jar install (which manages the secret folders (common, admin, mcp)).
set -eu
umask 077
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH
TMPDIR=/tmp
export TMPDIR
JVM_OPTS='-Duser.timezone=UTC -XX:TieredStopAtLevel=1'

VERSION=v18.2.0
VERSION_GIVEN=
REPO=jaeseongs95/veridger
JAVA=
JARS=
DRIVER_JAR=
UPDATER_ARG=
RESOLVED_TAG=
TMP_STAGE=
SIG_DIR=
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

# Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
RELEASE_SIGNING_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

die() { echo "install.sh: $*" >&2; exit 1; }
usage() {
  echo "Usage: sudo sh deploy/install.sh [--java=<path>] [--jars=<dir>] [--version=latest|vX.Y.Z] [--repo=<owner/name>] [--driver-jar=<file>] [--driver-class=<class>] [--owner-account=<account>] [--app-account=<account>] [--jdbc-url=<url>] [--schema=<name>] [--name=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--pg-dump=<path>] [--updater=<file>] [--service-account=<account>] [--platform=<platform>] [--home=<path>] [--winsw=<file>] [--root=<dir>] [--stdin] [--non-interactive]"
}
cleanup() {
  [ -z "$SIG_DIR" ] || rm -rf -- "$SIG_DIR"
  [ -z "$TMP_STAGE" ] || rm -rf -- "$TMP_STAGE"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The whole value has to match: a line-by-line tool would accept a value with a good line and any other line.
is_repo() {
  case $1 in
    *[!A-Za-z0-9_./-]*|*..*|/*|*/|./*|*/.|*/*/*) return 1 ;;
    */*) ;;
    *) return 1 ;;
  esac
  owner=${1%%/*}
  project=${1#*/}
  [ "${#owner}" -le 100 ] && [ "${#project}" -le 100 ]
}
is_release_tag() {
  numbers=${1#v}
  [ "v$numbers" = "$1" ] || return 1
  case $numbers in
    *[!0123456789.]*|.*|*.|*..*|*.*.*.*|0[0123456789]*|*.0[0123456789]*|*[0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789]*) return 1 ;;
    *.*.*) return 0 ;;
    *) return 1 ;;
  esac
}

require_sha256_tool() {
  if command -v sha256sum >/dev/null 2>&1; then
    HASH_TOOL=sha256sum
  elif command -v shasum >/dev/null 2>&1; then
    HASH_TOOL=shasum
  else
    die "sha256sum or shasum is required to verify release JARs"
  fi
}

compute_sha256() {
  if [ "$HASH_TOOL" = sha256sum ]; then
    sha256sum < "$1" | awk '{print tolower($1)}'
  else
    shasum -a 256 < "$1" | awk '{print tolower($1)}'
  fi
}

# The digest of the file with the name, or nothing. The rule of every reader of this file: a line is empty, a comment, or the
# digest and the plain name of one file, and no two names differ only in case.
sums_entry() {
  LC_ALL=C awk -v target="$2" '
    { sub(/\r$/, ""); if (/[\r\v\f]/) { bad = 1; exit }
      sub(/^[ \t]+/, ""); sub(/[ \t]+$/, ""); if ($0 == "" || /^#/) next }
    { name = $2; sub(/^\*/, "", name); key = tolower(name); stem = key; sub(/\..*$/, "", stem)
      if ($0 !~ /^[0-9a-fA-F]+[ \t]+\*?[A-Za-z0-9._-]+$/ || length($1) != 64 || name ~ /\.$/ \
          || stem ~ /^(con|prn|aux|nul|com[0-9]|lpt[0-9])$/ || key in seen) { bad = 1; exit }
      seen[key] = 1; if (name == target) val = tolower($1) }
    END { if (bad) exit 1; print val }
  ' "$1" || die "SHA256SUMS has a malformed line or more than one entry for one file"
}

verify_sha256_entry() {
  expected=$(sums_entry "$1" "$3") || exit 1
  [ -n "$expected" ] || die "SHA256SUMS has no entry for $3"
  actual=$(compute_sha256 "$2")
  [ "$actual" = "$expected" ] || die "SHA-256 verification failed for $3"
}

verify_release_signature() {
  sums_file=$1
  sig_file=$2
  ssh_keygen=
  for candidate in /usr/bin/ssh-keygen /bin/ssh-keygen; do
    if [ -x "$candidate" ]; then ssh_keygen=$candidate; break; fi
  done
  [ -n "$ssh_keygen" ] || die "ssh-keygen (OpenSSH 8.0 or newer) is required in /usr/bin or /bin"
  [ -s "$sig_file" ] || die "SHA256SUMS.sig is missing or empty; unsigned releases are refused"
  SIG_DIR=$(umask 077 && mktemp -d) || die "cannot create private directory for signature verification"
  chmod 0700 "$SIG_DIR"
  allowed_file=$SIG_DIR/allowed_signers
  printf 'veridger-release namespaces="veridger-release" %s\n' "$RELEASE_SIGNING_KEY" > "$allowed_file"
  if detail=$("$ssh_keygen" -Y verify -f "$allowed_file" -I veridger-release -n veridger-release -s "$sig_file" < "$sums_file" 2>&1); then
    rm -rf -- "$SIG_DIR"
    SIG_DIR=
    return 0
  fi
  rm -rf -- "$SIG_DIR"
  SIG_DIR=
  detail=$(printf '%s\n' "$detail" | sed -n '1p')
  die "invalid SHA256SUMS signature ($detail)"
}

verify_release_version() {
  sums_file=$1
  expected=$2
  first_line=$(sed -n '1p' "$sums_file" | tr -d '\r')
  tag=${first_line#'# veridger-release '}
  if [ "$tag" = "$first_line" ] || ! is_release_tag "$tag"; then
    die "signed SHA256SUMS first line is not '# veridger-release vX.Y.Z'"
  fi
  if [ "$expected" != latest ] && [ "$tag" != "$expected" ]; then
    die "signed SHA256SUMS belongs to $tag, not $expected"
  fi
  RESOLVED_TAG=$tag
}

check_no_symlink_ancestors() {
  target=$1
  label=$2
  cur=$target
  while [ "${cur%/}" != "$cur" ] && [ "$cur" != "/" ]; do cur=${cur%/}; done
  while [ -n "$cur" ] && [ "$cur" != "/" ] && [ "$cur" != "." ]; do
    [ ! -L "$cur" ] || die "$label crosses a symbolic link: $cur"
    parent=$(dirname -- "$cur")
    while [ "${parent%/}" != "$parent" ] && [ "$parent" != "/" ]; do parent=${parent%/}; done
    [ "$parent" != "$cur" ] || break
    cur=$parent
  done
  case $target in
    /*) ;;
    *)
      cur=$PWD
      while [ -n "$cur" ] && [ "$cur" != "/" ] && [ "$cur" != "." ]; do
        [ ! -L "$cur" ] || die "$label crosses a symbolic link: $cur"
        parent=$(dirname -- "$cur")
        [ "$parent" != "$cur" ] || break
        cur=$parent
      done
      ;;
  esac
}

copy_regular_no_link() {
  src=$1
  dst=$2
  label=$3
  [ ! -L "$src" ] && [ -f "$src" ] || die "$label is missing or not a regular file: $src"
  cp -P -- "$src" "$dst" || die "cannot copy $label"
  [ ! -L "$dst" ] && [ -f "$dst" ] || die "$label is not a regular file after staging"
}

verify_staged_release() {
  expected_tag=$1
  [ -f "$TMP_STAGE/SHA256SUMS" ] || die "SHA256SUMS is missing in staged release"
  verify_release_signature "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/SHA256SUMS.sig"
  verify_release_version "$TMP_STAGE/SHA256SUMS" "$expected_tag"
  for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/$asset" "$asset"
  done
  # a release before 18.1.0 has no ledger-server-tool.jar and its SHA256SUMS does not name it
  server_tool_digest=$(sums_entry "$TMP_STAGE/SHA256SUMS" ledger-server-tool.jar) || exit 1
  if [ -n "$server_tool_digest" ] || [ -f "$TMP_STAGE/ledger-server-tool.jar" ]; then
    [ -f "$TMP_STAGE/ledger-server-tool.jar" ] || die "ledger-server-tool.jar is missing in staged release"
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/ledger-server-tool.jar" ledger-server-tool.jar
  fi
  if [ -f "$TMP_STAGE/veridger-updater.sh" ]; then
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/veridger-updater.sh" "veridger-updater.sh"
  fi
}

# Downloads "$base_url/$1" into the stage. A connection gets 15 seconds, as in the Java commands. $2 is the most bytes that the file may
# have and $3 the most seconds that it may take: 1 MiB and a minute for a list, a signature or a script of a few thousand bytes,
# 256 MiB (the limit of the host updater) and 20 minutes for a JAR, of which the largest has about
# 70 MB: that is a line of half a megabit a second. A file that fails is not used, whatever part of it is there.
fetch() {
  curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 --max-redirs 5 --connect-timeout 15 --max-filesize "$2" --max-time "$3" \
    "$base_url/$1" -o "$TMP_STAGE/$1" || die "failed to download $1 from $base_url"
}

download_release_jars() {
  command -v curl >/dev/null 2>&1 || die "curl is required when --jars is omitted"
  if [ "$VERSION" = "latest" ]; then
    base_url="https://github.com/$REPO/releases/latest/download"
  else
    base_url="https://github.com/$REPO/releases/download/$VERSION"
  fi
  echo "install.sh: downloading Veridger release artifacts from $base_url ..."
  fetch SHA256SUMS 1048576 60
  fetch SHA256SUMS.sig 16384 60
  verify_release_signature "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/SHA256SUMS.sig"
  verify_release_version "$TMP_STAGE/SHA256SUMS" "$VERSION"
  echo "install.sh: signature verified for release $RESOLVED_TAG"
  for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    fetch "$asset" 268435456 1200
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/$asset" "$asset"
  done
  # the files that only some releases have
  for asset in ledger-server-tool.jar veridger-updater.sh; do
    digest=$(sums_entry "$TMP_STAGE/SHA256SUMS" "$asset") || exit 1
    [ -n "$digest" ] || continue
    case $asset in
      *.jar) fetch "$asset" 268435456 1200 ;;
      *) fetch "$asset" 1048576 60 ;;
    esac
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/$asset" "$asset"
  done
  verify_staged_release "$RESOLVED_TAG"
}

stage_local_release() {
  check_no_symlink_ancestors "$JARS" "the jars directory"
  [ -d "$JARS" ] || die "the jars directory does not exist: $JARS"
  local_signed=0
  if [ -e "$JARS/SHA256SUMS" ] || [ -e "$JARS/SHA256SUMS.sig" ] || [ -L "$JARS/SHA256SUMS" ] || [ -L "$JARS/SHA256SUMS.sig" ]; then
    local_signed=1
  fi
  for asset in ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar; do
    copy_regular_no_link "$JARS/$asset" "$TMP_STAGE/$asset" "$asset"
  done
  for opt in ledger-server-tool.jar SHA256SUMS SHA256SUMS.sig; do
    if [ -e "$JARS/$opt" ] || [ -L "$JARS/$opt" ]; then
      copy_regular_no_link "$JARS/$opt" "$TMP_STAGE/$opt" "$opt"
    fi
  done
  if [ -n "$UPDATER_ARG" ]; then
    check_no_symlink_ancestors "$UPDATER_ARG" "the host updater script"
    copy_regular_no_link "$UPDATER_ARG" "$TMP_STAGE/veridger-updater.sh" "veridger-updater.sh"
  elif [ -e "$JARS/veridger-updater.sh" ] || [ -L "$JARS/veridger-updater.sh" ]; then
    copy_regular_no_link "$JARS/veridger-updater.sh" "$TMP_STAGE/veridger-updater.sh" "veridger-updater.sh"
  elif [ -e "$SCRIPT_DIR/veridger-updater.sh" ] || [ -L "$SCRIPT_DIR/veridger-updater.sh" ]; then
    check_no_symlink_ancestors "$SCRIPT_DIR/veridger-updater.sh" "the host updater script"
    copy_regular_no_link "$SCRIPT_DIR/veridger-updater.sh" "$TMP_STAGE/veridger-updater.sh" "veridger-updater.sh"
  fi
  if [ "$local_signed" = 1 ] || [ -e "$TMP_STAGE/SHA256SUMS" ] || [ -e "$TMP_STAGE/SHA256SUMS.sig" ]; then
    expected_tag=latest
    [ -z "$VERSION_GIVEN" ] || expected_tag=$VERSION
    verify_staged_release "$expected_tag"
  elif [ -n "$VERSION_GIVEN" ]; then
    RESOLVED_TAG=$VERSION
  fi
}

stage_driver() {
  [ -n "$DRIVER_JAR" ] || return 0
  driver_name=${DRIVER_JAR##*/}
  case $driver_name in
    *.jar) ;;
    *) die "the JDBC driver jar must end in .jar" ;;
  esac
  case ${driver_name%.jar} in
    ''|*[!A-Za-z0-9._+-]*) die "the JDBC driver jar name contains an invalid character" ;;
  esac
  check_no_symlink_ancestors "$DRIVER_JAR" "the JDBC driver jar"
  mkdir -m 0700 "$TMP_STAGE/driver"
  copy_regular_no_link "$DRIVER_JAR" "$TMP_STAGE/driver/$driver_name" "the JDBC driver jar"
  driver_sha256=$(compute_sha256 "$TMP_STAGE/driver/$driver_name")
  [ -n "$driver_sha256" ] || die "cannot compute SHA-256 of the JDBC driver jar"
  echo "install.sh: the JDBC driver $driver_name that is installed has SHA-256 $driver_sha256. Check that it is the one its publisher gives."
  DRIVER_JAR=$TMP_STAGE/driver/$driver_name
}

PENDING=
for arg in "$@"; do
  shift
  if [ -n "$PENDING" ]; then
    case $arg in ''|--*) die "missing value for $PENDING" ;; esac
    arg=$PENDING=$arg
    PENDING=
  fi
  if [ "$arg" = "-h" ] || [ "$arg" = "--help" ]; then usage; exit 0; fi
  case $arg in
    --java|--jars|--version|--repo|--updater|--driver-jar|--name|--platform|--home|--winsw|--driver-class|--owner-account|--app-account|--jdbc-url|--schema|--mcp-port|--admin-port|--mcp-host|--admin-host|--pg-dump|--service-account|--root)
      PENDING=$arg ;;
    --*=) die "missing value for ${arg%=}" ;;
    --java=*) JAVA=${arg#*=} ;;
    --jars=*) JARS=${arg#*=} ;;
    --version=*) VERSION=${arg#*=}; VERSION_GIVEN=1 ;;
    --repo=*) REPO=${arg#*=}; set -- "$@" "$arg" ;;
    --updater=*) UPDATER_ARG=${arg#*=} ;;
    --driver-jar=*) DRIVER_JAR=${arg#*=} ;;
    --name=*) set -- "$@" "$arg" ;;
    --platform=*) set -- "$@" "$arg" ;;
    --home=*) set -- "$@" "$arg" ;;
    --winsw=*) set -- "$@" "$arg" ;;
    --driver-class=*) set -- "$@" "$arg" ;;
    --owner-account=*) set -- "$@" "$arg" ;;
    --app-account=*) set -- "$@" "$arg" ;;
    --jdbc-url=*) set -- "$@" "$arg" ;;
    --schema=*) set -- "$@" "$arg" ;;
    --mcp-port=*) set -- "$@" "$arg" ;;
    --admin-port=*) set -- "$@" "$arg" ;;
    --mcp-host=*) set -- "$@" "$arg" ;;
    --admin-host=*) set -- "$@" "$arg" ;;
    --pg-dump=*) set -- "$@" "$arg" ;;
    --service-account=*) set -- "$@" "$arg" ;;
    --root=*) set -- "$@" "$arg" ;;
    --stdin) set -- "$@" "$arg" ;;
    --non-interactive) set -- "$@" "$arg" ;;
    *) die "unknown option: $arg" ;;
  esac
done
[ -z "$PENDING" ] || die "missing value for $PENDING"

is_repo "$REPO" || die "invalid --repo value"
if [ "$VERSION" != "latest" ] && ! is_release_tag "$VERSION"; then
  die "invalid --version tag (expected latest or vX.Y.Z)"
fi
[ -n "$JAVA" ] || JAVA=$(command -v java) || die "java is not installed: pass --java=<path> of a Java 25 runtime"
[ -f "$JAVA" ] && [ -x "$JAVA" ] || die "Java executable is not executable: $JAVA"

require_sha256_tool
TMP_STAGE=$(umask 077 && mktemp -d) || die "cannot create private staging directory"
chmod 0700 "$TMP_STAGE"

if [ -n "$JARS" ]; then stage_local_release; else download_release_jars; fi
stage_driver

set -- --jars="$TMP_STAGE" --java="$JAVA" "$@"
[ -z "$DRIVER_JAR" ] || set -- --driver-jar="$DRIVER_JAR" "$@"
[ ! -f "$TMP_STAGE/veridger-updater.sh" ] || set -- --updater="$TMP_STAGE/veridger-updater.sh" "$@"
[ -z "$RESOLVED_TAG" ] || set -- --version="$RESOLVED_TAG" "$@"

program=$TMP_STAGE/ledger-server-tool.jar
[ -f "$program" ] || program=$TMP_STAGE/ledger-cli.jar
"$JAVA" $JVM_OPTS -jar "$program" install "$@"
