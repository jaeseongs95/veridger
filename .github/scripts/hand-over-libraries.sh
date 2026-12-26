#!/usr/bin/env bash
# Takes the libraries that Gradle has downloaded from one job to another through the cache of GitHub, as one encrypted file.
#
# The metadata of Gradle name the repository of each library, and an entry of the cache of a public repository is not secret. The key
# that setup-gradle gets does not cover the libraries: it encrypts the configuration cache alone.
#
#   hand-over-libraries.sh seal   packs .gradle/libraries into .gradle/libraries.sealed
#   hand-over-libraries.sh open   unpacks it, when the cache had one
#
# The key is the secret GRADLE_ENCRYPTION_KEY. A run without the secrets, as in a fork, uses the public repositories: its files name
# no other address, and it packs them with a word that everybody knows. With a mirror and no key it stops.
set -euo pipefail

sealed=.gradle/libraries.sealed

if [ -z "${GRADLE_ENCRYPTION_KEY:-}" ]; then
  if [ -n "${NEXUS_MIRROR_URL:-}" ]; then
    echo "The libraries name the package mirror, and the secret GRADLE_ENCRYPTION_KEY that hides it is missing." >&2
    exit 1
  fi
  GRADLE_ENCRYPTION_KEY=public
fi
export GRADLE_ENCRYPTION_KEY

case "${1:-}" in
  seal)
    # compressed here, because the cache cannot make an encrypted file smaller
    tar -czf - -C .gradle libraries | openssl enc -aes-256-ctr -salt -pbkdf2 -pass env:GRADLE_ENCRYPTION_KEY -out "$sealed"
    ;;
  open)
    if [ ! -f "$sealed" ]; then
      echo "The cache has no libraries for this run."
      exit 0
    fi
    openssl enc -d -aes-256-ctr -salt -pbkdf2 -pass env:GRADLE_ENCRYPTION_KEY -in "$sealed" | tar -xzf - -C .gradle
    ;;
  *)
    echo "usage: hand-over-libraries.sh seal|open" >&2
    exit 2
    ;;
esac
