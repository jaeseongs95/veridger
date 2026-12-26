#!/bin/sh
# Lets apt take its packages from the package mirror, as configure-nexus-gradle-mirror.sh does for Gradle, while an image is built:
#   configure-nexus-apt-mirror.sh <file with the sources of the image> <folder that no layer holds>
# It writes apt.conf into that folder, and APT_CONFIG has to name the file. The login lies in the same folder and never in an
# argument, in the output or in a file of the image.
#
# NEXUS_MIRROR_APT_REPOSITORY is the name of the repository of the mirror that stands for the archive of the distribution. The
# suites, the components and the signing key stay those of the image, so apt checks the packages of the mirror as it does its own.
# Without the mirror apt.conf is empty and apt keeps the sources of the image, unless NEXUS_MIRROR_REQUIRED is true.
set -eu
umask 077

sources="$1"
folder="$2"
: > "$folder/apt.conf"

if [ -z "${NEXUS_MIRROR_URL:-}" ] || [ -z "${NEXUS_MIRROR_USER:-}" ] || [ -z "${NEXUS_MIRROR_PASSWORD:-}" ] \
  || [ -z "${NEXUS_MIRROR_APT_REPOSITORY:-}" ]; then
  if [ "${NEXUS_MIRROR_REQUIRED:-}" = true ]; then
    echo "This build takes the packages of apt from the package mirror alone. Set NEXUS_MIRROR_URL, NEXUS_MIRROR_USER," \
      "NEXUS_MIRROR_PASSWORD and NEXUS_MIRROR_APT_REPOSITORY." >&2
    exit 1
  fi
  echo "No apt repository of the Nexus mirror configured; apt uses the sources of the image."
  exit 0
fi

trimmed() {
  printf '%s' "$1" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'
}

refuse() {
  echo "$1" >&2
  exit 1
}

url="$(trimmed "$NEXUS_MIRROR_URL")"
user="$(trimmed "$NEXUS_MIRROR_USER")"
password="$(trimmed "$NEXUS_MIRROR_PASSWORD")"
repository="$(trimmed "$NEXUS_MIRROR_APT_REPOSITORY")"
case "$url" in
  https://?*) ;;
  *) refuse "The address of the Nexus mirror is no https address." ;;
esac
address="$(printf '%s' "${url#https://}" | sed 's:/*$::')"
case "$address" in
  *[!A-Za-z0-9.:/_-]*) refuse "The address of the Nexus mirror has a character that no address of a mirror needs." ;;
esac
case "$repository" in
  *[!A-Za-z0-9._-]*) refuse "NEXUS_MIRROR_APT_REPOSITORY is no name of a repository." ;;
esac
# the file of the login separates its words with blanks and has no way to write one
case "$user$password" in
  *[[:space:]]*) refuse "The login of the Nexus mirror has a blank, which apt cannot read." ;;
esac
if ! grep -q '^URIs: ' "$sources"; then
  refuse "The image has no sources that can be moved to the mirror."
fi

mirror="$address/repository/$repository"
sed "s|^URIs: .*|URIs: https://$mirror/|" "$sources" > "$folder/mirror.sources"
printf 'machine %s\nlogin %s\npassword %s\n' "$mirror" "$user" "$password" > "$folder/auth.conf"
cat > "$folder/apt.conf" <<CONF
Dir::Etc::sourcelist "$folder/mirror.sources";
Dir::Etc::sourceparts "/dev/null";
Dir::Etc::netrc "$folder/auth.conf";
CONF
echo "Configured the Nexus mirror as the only source of apt."
