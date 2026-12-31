#!/bin/sh
# Lets npm take its packages from the package mirror, as configure-nexus-gradle-mirror.sh does for Gradle.
#
# The address and the login come from the secrets of the workflow. They go into a file of the temporary folder of the job, which
# no cache and no artifact holds, and never into an argument of a command. The later steps get the name of the file alone.
#
# An image build has no runner: it names the file itself with NPM_CONFIG_USERCONFIG and deletes it in the same step. A build that is
# published sets NEXUS_MIRROR_REQUIRED=true and stops when a secret is missing.
set -eu

if [ -z "${NEXUS_MIRROR_URL:-}" ] || [ -z "${NEXUS_MIRROR_USER:-}" ] || [ -z "${NEXUS_MIRROR_PASSWORD:-}" ]; then
  if [ "${NEXUS_MIRROR_REQUIRED:-}" = true ]; then
    echo "This build takes the packages of npm from the package mirror alone. Set NEXUS_MIRROR_URL, NEXUS_MIRROR_USER and" \
      "NEXUS_MIRROR_PASSWORD." >&2
    exit 1
  fi
  echo "Nexus mirror secrets not configured; npm uses the upstream registry."
  exit 0
fi

trimmed() {
  printf '%s' "$1" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'
}

url="$(trimmed "$NEXUS_MIRROR_URL")"
case "$url" in
  https://?*) ;;
  *)
    echo "The address of the Nexus mirror is no https address." >&2
    exit 1
    ;;
esac
registry="$(printf '%s' "${url#https://}" | sed 's:/*$::')/repository/npm-group/"
login="$(printf '%s:%s' "$(trimmed "$NEXUS_MIRROR_USER")" "$(trimmed "$NEXUS_MIRROR_PASSWORD")" | base64 | tr -d '\r\n')"
if [ "${GITHUB_ACTIONS:-}" = true ]; then
  sh "$(dirname "$0")/hide-nexus-mirror.sh"
  # the runner hides the secrets as they are, and not this form of them
  printf '::add-mask::%s\n' "$login"
  config="$RUNNER_TEMP/npm-mirror.npmrc"
  printf 'NPM_CONFIG_USERCONFIG=%s\n' "$config" >> "$GITHUB_ENV"
else
  config="${NPM_CONFIG_USERCONFIG:?names the file that gets the login}"
fi

umask 077
printf 'registry=https://%s\n//%s:_auth=%s\n' "$registry" "$registry" "$login" > "$config"
echo "Configured the Nexus mirror as the registry of npm."
