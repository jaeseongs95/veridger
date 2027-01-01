#!/bin/sh
# deploy/install-hook.sh: thin pre-jar bootstrap for Veridger client hook installation on POSIX.
# Uses native system tools only: resolves Java, optionally downloads release JARs over HTTPS,
# verifies the Ed25519 SSH signature on SHA256SUMS with the pinned release key, verifies line 1
# ("# veridger-release vX.Y.Z"), stages files into a private mode-0700 directory without following
# symbolic links, re-verifies SHA-256 inside the protected directory, and hands off execution to
# ledger-hook-resident.jar install-hook.
set -eu
umask 077
# PATH and TMPDIR stay those of the user, unlike in install.sh, which root runs: a version manager puts the Java of the user into
# that PATH, and TMPDIR can name a temporary folder that is the user's alone.

VERSION=v18.4.0
VERSION_GIVEN=
REPO=jaeseongs95/veridger
JARS=
JAVA=
RESOLVED_TAG=
TMP_STAGE=
SIG_DIR=
HOSTS_SEEN=

# Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
RELEASE_SIGNING_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

die() { echo "install-hook.sh: $*" >&2; exit 1; }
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

usage() {
  echo "Usage: sh install-hook.sh [--version=latest|vX.Y.Z] [--release-tag=vX.Y.Z] [--repo=<owner/name>] [--jars=<dir>] [--hosts=codex,claude,antigravity] [--java=<path>] [--data-dir=<dir>] [--home-dir=<dir>] [--config-dir=<dir>] [--cli-bin=<dir>] [--no-autostart] [--no-cli] [--no-smoke]"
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
  [ -n "$ssh_keygen" ] || ssh_keygen=$(command -v ssh-keygen || true)
  [ -n "$ssh_keygen" ] || die "ssh-keygen (OpenSSH 8.0 or newer) is required to verify the release signature"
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
  for f in ledger-client-hook.jar ledger-hook-resident.jar; do
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/$f" "$f"
  done
  if [ -f "$TMP_STAGE/ledger-cli.jar" ]; then
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/ledger-cli.jar" ledger-cli.jar
  fi
}

# Downloads "$base_url/$1" into the stage. A connection gets 15 seconds, as in the Java commands. $2 is the most bytes that the file may
# have (0: any size) and $3 the most seconds that it may take: 1 MiB and a minute for a list, a signature or a script of a few thousand
# bytes, and 20 minutes for a JAR of any size, whose digest is in the signed list. The largest has about 70 MB: that is a line of half a
# megabit a second. A file that fails is not used, whatever part of it is there.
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
  echo "install-hook.sh: downloading Veridger hook JARs from $base_url ..."
  fetch SHA256SUMS 1048576 60
  fetch SHA256SUMS.sig 16384 60
  verify_release_signature "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/SHA256SUMS.sig"
  verify_release_version "$TMP_STAGE/SHA256SUMS" "$VERSION"
  echo "install-hook.sh: signature verified for release $RESOLVED_TAG"
  for f in ledger-client-hook.jar ledger-hook-resident.jar ledger-cli.jar; do
    fetch "$f" 0 1200
    verify_sha256_entry "$TMP_STAGE/SHA256SUMS" "$TMP_STAGE/$f" "$f"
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
  for f in ledger-client-hook.jar ledger-hook-resident.jar; do
    copy_regular_no_link "$JARS/$f" "$TMP_STAGE/$f" "$f"
  done
  for opt in ledger-cli.jar SHA256SUMS SHA256SUMS.sig; do
    if [ -e "$JARS/$opt" ] || [ -L "$JARS/$opt" ]; then
      copy_regular_no_link "$JARS/$opt" "$TMP_STAGE/$opt" "$opt"
    fi
  done
  if [ "$local_signed" = 1 ] || [ -e "$TMP_STAGE/SHA256SUMS" ] || [ -e "$TMP_STAGE/SHA256SUMS.sig" ]; then
    expected_tag=latest
    [ -z "$VERSION_GIVEN" ] || expected_tag=$VERSION
    verify_staged_release "$expected_tag"
  fi
}

PENDING_OPT=
for arg in "$@"; do
  shift
  if [ -n "$PENDING_OPT" ]; then
    case $arg in ''|--*) die "missing value for option: --$PENDING_OPT" ;; esac
    case $PENDING_OPT in
      version) VERSION=$arg; VERSION_GIVEN=1; set -- "$@" "--version=$arg" ;;
      release-tag) RESOLVED_TAG=$arg ;;
      repo) REPO=$arg; set -- "$@" "--repo=$arg" ;;
      jars) JARS=$arg ;;
      java) JAVA=$arg; set -- "$@" "--java=$arg" ;;
      *) set -- "$@" "--$PENDING_OPT=$arg" ;;
    esac
    PENDING_OPT=
    continue
  fi
  case $arg in
    --*) HOSTS_SEEN= ;;
  esac
  case $arg in
    -h|--help) usage; exit 0 ;;
    --*=) die "missing value for option: ${arg%=}" ;;
    --version) PENDING_OPT=version ;;
    --version=*) VERSION=${arg#*=}; VERSION_GIVEN=1; set -- "$@" "$arg" ;;
    --release-tag) PENDING_OPT=release-tag ;;
    --release-tag=*) RESOLVED_TAG=${arg#*=} ;;
    --repo) PENDING_OPT=repo ;;
    --repo=*) REPO=${arg#*=}; set -- "$@" "$arg" ;;
    --jars) PENDING_OPT=jars ;;
    --jars=*) JARS=${arg#*=} ;;
    --java) PENDING_OPT=java ;;
    --java=*) JAVA=${arg#*=}; set -- "$@" "$arg" ;;
    --data-dir) PENDING_OPT=data-dir ;;
    --home-dir) PENDING_OPT=home-dir ;;
    --config-dir) PENDING_OPT=config-dir ;;
    --cli-bin) PENDING_OPT=cli-bin ;;
    --hosts) HOSTS_SEEN=1; set -- "$@" "$arg" ;;
    --hosts=*|--data-dir=*|--home-dir=*|--config-dir=*|--cli-bin=*|--no-autostart|--no-cli|--no-smoke)
      set -- "$@" "$arg" ;;
    *)
      if [ -z "$HOSTS_SEEN" ]; then
        die "unknown option: $arg"
      fi
      set -- "$@" "$arg" ;;
  esac
done
[ -z "$PENDING_OPT" ] || die "missing value for option: --$PENDING_OPT"

is_repo "$REPO" || die "invalid --repo value"
if [ "$VERSION" != "latest" ] && ! is_release_tag "$VERSION"; then
  die "invalid --version tag (expected latest or vX.Y.Z)"
fi
[ -z "$RESOLVED_TAG" ] || is_release_tag "$RESOLVED_TAG" || die "invalid --release-tag value (expected vX.Y.Z)"
[ -n "$JAVA" ] || JAVA=$(command -v java) || die "Java 25 is required (pass --java=<path>)"
[ -f "$JAVA" ] && [ -x "$JAVA" ] || die "Java executable is not executable: $JAVA"

require_sha256_tool
TMP_STAGE=$(umask 077 && mktemp -d) || die "cannot create private staging directory"
chmod 0700 "$TMP_STAGE"

if [ -n "$JARS" ]; then stage_local_release; else download_release_jars; fi

set -- install-hook --jars="$TMP_STAGE" "$@"
[ -z "$RESOLVED_TAG" ] || set -- "$@" --release-tag="$RESOLVED_TAG"

"$JAVA" -jar "$TMP_STAGE/ledger-hook-resident.jar" "$@"
