#!/bin/sh
# deploy/veridger-updater.sh: thin Linux host updater invoked by systemd <name>-updater.path.
# Validates options and non-symlink host paths, then hands off directly to ledger-server-tool.jar
# host-update apply, which handles directory pinning, monotonic version checks, HTTPS fetch
# of SHA256SUMS and SHA256SUMS.sig, pinned Ed25519 signature verification, SHA-256 verification,
# backup, optional schema migration, service restart, health polling, and rollback.
set -eu
umask 077
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH
TMPDIR=/tmp
export TMPDIR
JVM_OPTS='-Duser.timezone=UTC -XX:TieredStopAtLevel=1'

NAME=veridger
MCP_PORT=8765
ADMIN_PORT=8865
REPO=jaeseongs95/veridger
LIB=
ETC=
JAVA=
JAVA_GIVEN=
HEALTH_CEILING=600

# The release key for a reader and for the release workflow, which compares it in every script; ledger-server-tool.jar checks the signature.
RELEASE_SIGNING_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

die() { echo "veridger-updater.sh: $*" >&2; exit 1; }
usage() {
  echo "Usage: veridger-updater.sh --name=<name> [--lib=<dir>] [--etc=<dir>] --mcp-port=<port> --admin-port=<port> --repo=<owner/name> [--health-ceiling=<seconds>] [--java=<path>]" >&2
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
}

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
# At most nine digits, which every number of the shell and of the Java command can hold.
is_positive() {
  case $1 in
    ''|0*|*[!0123456789]*|??????????*) return 1 ;;
  esac
}
is_port() { is_positive "$1" && [ "$1" -le 65535 ]; }

if [ "$#" -eq 0 ]; then
  usage
  exit 2
fi

for arg in "$@"; do
  if [ "$arg" = "-h" ] || [ "$arg" = "--help" ]; then usage; exit 0; fi
  case $arg in
    --*=) die "missing value for ${arg%=}" ;;
    --name=*) NAME=${arg#*=} ;;
    --lib=*) LIB=${arg#*=} ;;
    --etc=*) ETC=${arg#*=} ;;
    --mcp-port=*) MCP_PORT=${arg#*=} ;;
    --admin-port=*) ADMIN_PORT=${arg#*=} ;;
    --repo=*) REPO=${arg#*=} ;;
    --java=*) JAVA=${arg#*=}; JAVA_GIVEN=1 ;;
    --health-ceiling=*) HEALTH_CEILING=${arg#*=} ;;
    *) die "unknown option $arg" ;;
  esac
done

case $NAME in
  ''|[!a-z]*|*[!a-z0-9-]*|*-|????????????????????????*) die "invalid instance name" ;;
esac
case $NAME in
  *-admin) die "invalid instance name" ;;
esac
is_port "$MCP_PORT" || die "invalid mcp-port"
is_port "$ADMIN_PORT" || die "invalid admin-port"
is_positive "$HEALTH_CEILING" || die "invalid health-ceiling"
is_repo "$REPO" || die "invalid repo"

[ -n "$LIB" ] || LIB=/opt/$NAME
[ -n "$ETC" ] || ETC=/etc/$NAME
for path in "$LIB" "$ETC"; do
  case $path in //*|/\\*|[!/]*) die "expected an absolute path: $path" ;; esac
done
check_no_symlink_ancestors "$LIB" "lib directory"
check_no_symlink_ancestors "$ETC" "etc directory"
[ ! -L "$ETC/update" ] && [ ! -L "$ETC/update/request.properties" ] || die "refused symbolic link in update path"
# a release before 18.1.0 has the command in ledger-cli.jar
PROGRAM=$LIB/ledger-server-tool.jar
if [ ! -e "$PROGRAM" ] && [ ! -L "$PROGRAM" ] && [ -e "$LIB/ledger-cli.jar" ]; then
  PROGRAM=$LIB/ledger-cli.jar
fi
[ ! -L "$PROGRAM" ] && [ -f "$PROGRAM" ] || die "missing or unsafe $PROGRAM"

[ -n "$JAVA" ] || JAVA=$(command -v java) || die "java is not installed: pass --java=<path>"
[ -f "$JAVA" ] && [ -x "$JAVA" ] || die "Java executable is not executable: $JAVA"

# The admin web reads the status of the update, which Java creates with the mask of this process and does not change afterwards.
# What has to stay private gets its mode from Java.
umask 022

if [ -n "${JAVA_GIVEN:-}" ]; then
  exec "$JAVA" $JVM_OPTS -jar "$PROGRAM" host-update apply \
    --name="$NAME" --lib="$LIB" --etc="$ETC" \
    --mcp-port="$MCP_PORT" --admin-port="$ADMIN_PORT" \
    --repo="$REPO" --health-ceiling="$HEALTH_CEILING" --java="$JAVA"
fi
exec "$JAVA" $JVM_OPTS -jar "$PROGRAM" host-update apply \
  --name="$NAME" --lib="$LIB" --etc="$ETC" \
  --mcp-port="$MCP_PORT" --admin-port="$ADMIN_PORT" \
  --repo="$REPO" --health-ceiling="$HEALTH_CEILING"
