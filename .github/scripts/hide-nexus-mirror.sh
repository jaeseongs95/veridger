#!/bin/sh
# Hides the address of the package mirror in the log of a job. The runner hides a secret as it is and no part of it, while an error
# of Gradle names the host alone or the number behind it. The scripts that configure the mirror for Gradle and pip run it on a
# runner; a workflow that builds an image runs it by itself, because the runner does not read the output of an image build for
# commands. It checks nothing: the scripts that configure the mirror refuse a login that is not complete.
set -eu

url="$(printf '%s' "${NEXUS_MIRROR_URL:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
address="${url#*://}"
address="${address%%/*}"
host="${address%%:*}"
if [ -z "$host" ]; then
  exit 0
fi

# The numbers of the host, one on a line. The shell of the Windows runners has no getent, but both runners have PowerShell. A host
# that this computer cannot look up has no number to hide.
numbers() {
  if command -v getent > /dev/null; then
    getent ahosts "$host" 2> /dev/null | awk '{print $1}' | sort -u
  elif command -v pwsh > /dev/null; then
    MIRROR_HOST="$host" pwsh -NoProfile -NonInteractive \
      -Command '[System.Net.Dns]::GetHostAddresses($env:MIRROR_HOST).IPAddressToString' 2> /dev/null | tr -d '\r' | sort -u
  fi
}

{
  printf '%s\n' "$address" "$host"
  numbers
} | while IFS= read -r part; do
  if [ -n "$part" ]; then
    printf '::add-mask::%s\n' "$part"
  fi
done
