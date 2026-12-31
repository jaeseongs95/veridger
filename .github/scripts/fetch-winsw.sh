#!/usr/bin/env bash
# Gets WinSW 2.12.0, which the tests of the installed Windows services run, from the release of its project, and accepts it
# only with a digest that the installer accepts. The repository holds no copy of it. A file that an earlier run left at the
# place is taken when its digest is accepted; otherwise it is downloaded.
#
# fetch-winsw.sh <file to write> <install.cmd that lists the digests>
set -euo pipefail

target="$1"
installer="$2"

known="$(sed -n 's/^for %%H in (\([0-9a-f ]*\)) do if \/i "%VI_ACTUAL%"=="%%H".*/\1/p' "$installer")"
if [[ -z "$known" ]]; then
  echo "::error::$installer lists no digest of WinSW."
  exit 1
fi

# the digest is read from the input: given a path with a backslash, as the runners of Windows pass it, sha256sum starts its
# line with a backslash
accepted() {
  [[ -f "$target" && " $known " == *" $(sha256sum < "$target" | cut -d ' ' -f 1) "* ]]
}

if ! accepted; then
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --tlsv1.2 --retry 3 --output "$target" \
    https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW-x64.exe
  if ! accepted; then
    echo "::error::The downloaded WinSW has the SHA-256 $(sha256sum < "$target" | cut -d ' ' -f 1), which the installer does not accept."
    rm -f -- "$target"
    exit 1
  fi
fi
echo "WinSW 2.12.0 with the SHA-256 $(sha256sum < "$target" | cut -d ' ' -f 1) is at its place."
