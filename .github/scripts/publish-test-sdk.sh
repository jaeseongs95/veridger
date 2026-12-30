#!/usr/bin/env bash
# Uploads one package of the test SDK, as the release holds it, to one registry.
#
# publish-test-sdk.sh <github|mirror> <maven|npm|pypi> <folder of the packages> <version>
#
#   github: GitHub Packages of the repository, with GITHUB_TOKEN. It has no registry for Python packages.
#   mirror: the hosted repositories of the package mirror, with the address and the login of the uploads, which are not the ones
#           of the reads. A repository without them, such as a fork, uploads nothing and says so in the summary of the run.
#
# A registry keeps a version for good and refuses it the second time, so a run that failed is started again for its failed jobs
# alone. No login is an argument of a command: it is in the environment, in a private file for the time of the call or on standard input.
set -euo pipefail

registry="$1"
kind="$2"
packages="$(cd "$3" && pwd)"
version="$4"
root="$(cd "$(dirname "$0")/../.." && pwd)"

trimmed() {
  printf '%s' "$1" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'
}

case "$registry" in
  github)
    maven="https://maven.pkg.github.com/$GITHUB_REPOSITORY"
    npm="npm.pkg.github.com/"
    user="$GITHUB_ACTOR"
    password="$GITHUB_TOKEN"
    npm_login="_authToken=$password"
    ;;
  mirror)
    if [ -z "${NEXUS_PUBLISH_URL:-}" ] || [ -z "${NEXUS_PUBLISH_USER:-}" ] || [ -z "${NEXUS_PUBLISH_PASSWORD:-}" ]; then
      nothing="NOT uploaded: the $kind package $version did not go to the package mirror, because the secrets NEXUS_PUBLISH_URL, NEXUS_PUBLISH_USER and NEXUS_PUBLISH_PASSWORD are not all set."
      echo "::warning::$nothing"
      if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
        printf '%s\n' "$nothing" >> "$GITHUB_STEP_SUMMARY"
      fi
      exit 0
    fi
    url="$(trimmed "$NEXUS_PUBLISH_URL" | sed 's:/*$::')"
    case "$url" in
      https://?*) ;;
      *)
        echo "The address of the Nexus mirror is no https address." >&2
        exit 1
        ;;
    esac
    maven="$url/repository/maven-releases"
    npm="${url#https://}/repository/npm-hosted/"
    pypi="$url/repository/pypi-hosted/"
    user="$(trimmed "$NEXUS_PUBLISH_USER")"
    password="$(trimmed "$NEXUS_PUBLISH_PASSWORD")"
    login="$(printf '%s:%s' "$user" "$password" | base64 | tr -d '\r\n')"
    HIDE_ADDRESS="$url" sh "$root/.github/scripts/hide-address.sh"
    # the runner hides the secrets as they are, and not this form of them
    printf '::add-mask::%s\n' "$login"
    npm_login="_auth=$login"
    ;;
  *)
    echo "no such registry: $registry" >&2
    exit 1
    ;;
esac

case "$registry-$kind" in
  *-maven)
    SDK_VERSION="$version" SDK_JAR="$packages/ledger-test-adapter.jar" SDK_REPOSITORY="$maven" SDK_USER="$user" \
      SDK_PASSWORD="$password" "$root/gradlew" --no-daemon -p "$root/adapters/publish" publish
    ;;
  *-npm)
    config="$(umask 077 && mktemp)"
    trap 'rm -f -- "$config"' EXIT
    printf '//%s:%s\n' "$npm" "$npm_login" > "$config"
    NPM_CONFIG_USERCONFIG="$config" npm publish "$packages/jaeseongs95-veridger-test-adapter-$version.tgz" \
      --ignore-scripts --registry "https://$npm"
    ;;
  mirror-pypi)
    # the form that every Python registry takes; the login is an Authorization header read from standard input
    printf 'header = "Authorization: Basic %s"\n' "$login" | curl --config - --fail-with-body --silent --show-error \
      --form-string ':action=file_upload' --form-string 'protocol_version=1' --form-string 'metadata_version=2.4' \
      --form-string 'name=veridger-pytest' --form-string "version=$version" \
      --form-string 'filetype=bdist_wheel' --form-string 'pyversion=py3' \
      --form "content=@$packages/veridger_pytest-$version-py3-none-any.whl" "$pypi"
    ;;
  *)
    echo "$registry has no registry for $kind" >&2
    exit 1
    ;;
esac
echo "Uploaded the $kind package $version to $registry."
