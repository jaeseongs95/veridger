#!/usr/bin/env bash
# Uploads one package of the test SDK, as the release holds it, to GitHub Packages of the repository, with GITHUB_TOKEN. It has
# no registry for Python packages.
#
# publish-test-sdk.sh github <maven|npm> <folder of the packages> <version>
#
# The first argument names the registry. The workflow on main runs the script of the released tag, and the scripts of the
# releases of before take the argument, so it stays.
#
# A registry keeps a version for good and refuses it the second time, so a run that failed is started again for its failed jobs
# alone. No login is an argument of a command: it is in the environment or in a private file for the time of the call.
set -euo pipefail

registry="$1"
kind="$2"
packages="$(cd "$3" && pwd)"
version="$4"
root="$(cd "$(dirname "$0")/../.." && pwd)"

if [ "$registry" != github ]; then
  echo "no such registry: $registry" >&2
  exit 1
fi

case "$kind" in
  maven)
    SDK_VERSION="$version" SDK_JAR="$packages/ledger-test-adapter.jar" SDK_REPOSITORY="https://maven.pkg.github.com/$GITHUB_REPOSITORY" \
      SDK_USER="$GITHUB_ACTOR" SDK_PASSWORD="$GITHUB_TOKEN" "$root/gradlew" --no-daemon -p "$root/adapters/publish" publish
    ;;
  npm)
    config="$(umask 077 && mktemp)"
    trap 'rm -f -- "$config"' EXIT
    printf '//npm.pkg.github.com/:_authToken=%s\n' "$GITHUB_TOKEN" > "$config"
    NPM_CONFIG_USERCONFIG="$config" npm publish "$packages/jaeseongs95-veridger-test-adapter-$version.tgz" \
      --ignore-scripts --registry "https://npm.pkg.github.com/"
    ;;
  *)
    echo "$registry has no registry for $kind" >&2
    exit 1
    ;;
esac
echo "Uploaded the $kind package $version to $registry."
