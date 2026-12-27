#!/usr/bin/env bash
# Takes the libraries that Gradle has downloaded from one job to another through the cache of GitHub, as one encrypted file.
#
# The metadata of Gradle name the repository of each library, and an entry of the cache of a public repository is not secret. The key
# that setup-gradle gets does not cover the libraries: it encrypts the configuration cache alone.
#
#   hand-over-libraries.sh seal   packs .gradle/libraries into .gradle/libraries.sealed
#   hand-over-libraries.sh open   unpacks it, when the cache had one
#
# The encryption alone does not show a change of the file, so its first line is a code made with the key over the rest (HMAC-SHA-256
# of the digest), and the file is opened only when that code is right.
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

# The code over the standard input. The key goes through the environment, as no other process may read it from a command line.
code() {
  perl -MDigest::SHA=hmac_sha256_hex -e '
    binmode STDIN;
    my $digest = Digest::SHA->new(256)->addfile(*STDIN)->hexdigest;
    print hmac_sha256_hex("libraries $digest", $ENV{GRADLE_ENCRYPTION_KEY}), "\n";'
}

case "${1:-}" in
  seal)
    # compressed here, because the cache cannot make an encrypted file smaller
    encrypted="$sealed.part"
    trap 'rm -f "$encrypted"' EXIT
    tar -czf - -C .gradle libraries | openssl enc -aes-256-ctr -salt -pbkdf2 -pass env:GRADLE_ENCRYPTION_KEY -out "$encrypted"
    { code < "$encrypted"; cat "$encrypted"; } > "$sealed"
    ;;
  open)
    if [ ! -f "$sealed" ]; then
      echo "The cache has no libraries for this run."
      exit 0
    fi
    if [ "$(head -c 64 "$sealed" | tr -d '\0')" != "$(tail -c +66 "$sealed" | code)" ]; then
      echo "The file of the libraries is not the one that was sealed with this key." >&2
      exit 1
    fi
    tail -c +66 "$sealed" | openssl enc -d -aes-256-ctr -salt -pbkdf2 -pass env:GRADLE_ENCRYPTION_KEY | tar -xzf - -C .gradle
    ;;
  *)
    echo "usage: hand-over-libraries.sh seal|open" >&2
    exit 2
    ;;
esac
