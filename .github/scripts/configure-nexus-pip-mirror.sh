#!/bin/sh
# Lets pip take its packages from the package mirror, as configure-nexus-gradle-mirror.sh does for Gradle. It runs before the step
# that sets up Python: that one updates pip itself when the runner does not have the wanted version of Python.
#
# The address and the login come from the secrets of the workflow. They go into a file of the temporary folder of the job, which
# no cache and no artifact holds, and never into an argument of a command. The later steps get the name of the file alone.
# The index is the group of the mirror, which has the packages of this project beside those of the public index.
set -eu

if [ -z "${NEXUS_MIRROR_URL:-}" ] || [ -z "${NEXUS_MIRROR_USER:-}" ] || [ -z "${NEXUS_MIRROR_PASSWORD:-}" ]; then
  if [ "${NEXUS_MIRROR_REQUIRED:-}" = true ]; then
    echo "This build takes the packages of pip from the package mirror alone. Set the three secrets of the mirror." >&2
    exit 1
  fi
  echo "Nexus mirror secrets not configured; pip uses the upstream index."
  exit 0
fi

trimmed() {
  printf '%s' "$1" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'
}

# The value with every byte but the unreserved ones of RFC 3986 as %XX, for the login part of a URL.
encoded() {
  printf '%s' "$1" | od -An -v -tx1 | tr -s ' ' '\n' | while read -r byte; do
    case "$byte" in
      '') ;;
      3[0-9] | 4[1-9a-f] | 5[0-9a] | 6[1-9a-f] | 7[0-9a] | 2d | 2e | 5f | 7e) printf '%b' "\\0$(printf '%03o' "0x$byte")" ;;
      *) printf '%%%s' "$byte" | tr 'a-f' 'A-F' ;;
    esac
  done
}

# The runner hides the secrets as they are, and not another form of one, so the encoded login is named to it, as the other script
# names the parts of the address. It reads %25 as %.
hide() {
  printf '::add-mask::%s\n' "$(printf '%s' "$1" | sed 's/%/%25/g')"
}

url="$(trimmed "$NEXUS_MIRROR_URL")"
case "$url" in
  https://?*) ;;
  *)
    echo "The address of the Nexus mirror is no https address." >&2
    exit 1
    ;;
esac
address="$(printf '%s' "${url#https://}" | sed 's:/*$::')"
user="$(encoded "$(trimmed "$NEXUS_MIRROR_USER")")"
password="$(encoded "$(trimmed "$NEXUS_MIRROR_PASSWORD")")"
sh "$(dirname "$0")/hide-nexus-mirror.sh"
hide "$user"
hide "$password"

config="$RUNNER_TEMP/pip-mirror.conf"
umask 077
printf '[global]\nindex-url = https://%s:%s@%s/repository/pypi-group/simple\n' "$user" "$password" "$address" > "$config"
printf 'PIP_CONFIG_FILE=%s\n' "$config" >> "$GITHUB_ENV"
echo "Configured the Nexus mirror as the index of pip."
