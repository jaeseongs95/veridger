#!/bin/sh
# deploy/veridger-updater.sh: thin Linux host updater invoked by systemd <name>-updater.path.
# Validates options and non-symlink host paths, then hands off directly to ledger-cli.jar
# host-update apply, which handles directory pinning, monotonic version checks, HTTPS fetch
# of SHA256SUMS and SHA256SUMS.sig, pinned Ed25519 signature verification, SHA-256 verification,
# backup, optional schema migration, service restart, health polling, and rollback.
set -eu
umask 077
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH
TMPDIR=/tmp
export TMPDIR
JVM_OPTS=-Duser.timezone=UTC

NAME=veridger
MCP_PORT=8765
ADMIN_PORT=8865
REPO=jaeseongs95/veridger
LIB=
ETC=
JAVA=
JAVA_GIVEN=
HEALTH_CEILING=600

# Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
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

if [ "$#" -eq 0 ]; then
  usage
  exit 2
fi

for arg in "$@"; do
  if [ "$arg" = "-h" ] || [ "$arg" = "--help" ]; then usage; exit 0; fi
  case $arg in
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
printf '%s\n' "$MCP_PORT" | grep -Eq '^[0-9]{1,5}$' && [ "$MCP_PORT" -ge 1 ] && [ "$MCP_PORT" -le 65535 ] || die "invalid mcp-port"
printf '%s\n' "$ADMIN_PORT" | grep -Eq '^[0-9]{1,5}$' && [ "$ADMIN_PORT" -ge 1 ] && [ "$ADMIN_PORT" -le 65535 ] || die "invalid admin-port"
printf '%s\n' "$HEALTH_CEILING" | grep -Eq '^[0-9]+$' && [ "$HEALTH_CEILING" -ge 1 ] || die "invalid health-ceiling"
printf '%s\n' "$REPO" | grep -Eq '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' || die "invalid repo"

[ -n "$LIB" ] || LIB=/opt/$NAME
[ -n "$ETC" ] || ETC=/etc/$NAME
check_no_symlink_ancestors "$LIB" "lib directory"
check_no_symlink_ancestors "$ETC" "etc directory"
[ ! -L "$ETC/update" ] && [ ! -L "$ETC/update/request.properties" ] || die "refused symbolic link in update path"
[ ! -L "$LIB/ledger-cli.jar" ] && [ -f "$LIB/ledger-cli.jar" ] || die "missing or unsafe ledger-cli.jar"

[ -n "$JAVA" ] || JAVA=$(command -v java) || die "java is not installed: pass --java=<path>"
[ -f "$JAVA" ] && [ -x "$JAVA" ] || die "Java executable is not executable: $JAVA"

if [ -n "${JAVA_GIVEN:-}" ]; then
  exec "$JAVA" $JVM_OPTS -jar "$LIB/ledger-cli.jar" host-update apply \
    --name="$NAME" --lib="$LIB" --etc="$ETC" \
    --mcp-port="$MCP_PORT" --admin-port="$ADMIN_PORT" \
    --repo="$REPO" --health-ceiling="$HEALTH_CEILING" --java="$JAVA"
fi
exec "$JAVA" $JVM_OPTS -jar "$LIB/ledger-cli.jar" host-update apply \
  --name="$NAME" --lib="$LIB" --etc="$ETC" \
  --mcp-port="$MCP_PORT" --admin-port="$ADMIN_PORT" \
  --repo="$REPO" --health-ceiling="$HEALTH_CEILING"
