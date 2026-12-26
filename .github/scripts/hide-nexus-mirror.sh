#!/bin/sh
# Hides the address of the package mirror in the log of a job. The runner hides a secret as it is and no part of it, while an error
# of Gradle or apt names the host alone or the number behind it. It runs on the runner and not in an image build, whose output the
# runner does not read for commands. It checks nothing: the scripts that configure the mirror refuse a login that is not complete.
set -eu

url="$(printf '%s' "${NEXUS_MIRROR_URL:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
address="${url#*://}"
address="${address%%/*}"
host="${address%%:*}"
if [ -z "$host" ]; then
  exit 0
fi

# A host that this computer cannot look up has no number to hide.
numbers="$(getent ahosts "$host" 2> /dev/null | awk '{print $1}' | sort -u)"
for part in "$address" "$host" $numbers; do
  printf '::add-mask::%s\n' "$part"
done
