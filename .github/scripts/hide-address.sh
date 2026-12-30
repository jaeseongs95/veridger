#!/bin/sh
# Hides the address of a server in the log of a job: the value of HIDE_ADDRESS, which comes through the environment as no
# argument of a command may hold a secret. The runner hides a secret as it is and no part of it, while an error of a program
# names the host alone or the number behind it.
set -eu

url="$(printf '%s' "${HIDE_ADDRESS:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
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
    LOOKUP_HOST="$host" pwsh -NoProfile -NonInteractive \
      -Command '[System.Net.Dns]::GetHostAddresses($env:LOOKUP_HOST).IPAddressToString' 2> /dev/null | tr -d '\r' | sort -u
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
