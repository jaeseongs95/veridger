#!/usr/bin/env sh
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper for the Veridger JUnit 5 test client adapter.
# Injects Veridger system properties into Surefire/Failsafe and never performs network calls itself.
#
# Usage:
#   veridger-maven.sh [--manifest-out=<file>] [--results-out=<file>] [--framework=<name>]
#                     [--default-kind=<code>] [--project-root=<dir>] [--mvn=<binary>] [--] [extra mvn args...]

set -eu

MANIFEST_OUT=""
RESULTS_OUT=""
FRAMEWORK="junit5"
DEFAULT_KIND=""
PROJECT_ROOT="$(pwd)"
MVN_BIN="mvn"

while [ "$#" -gt 0 ]; do
  case "$1" in
    --manifest-out=*)
      MANIFEST_OUT="${1#--manifest-out=}"
      shift
      ;;
    --results-out=*)
      RESULTS_OUT="${1#--results-out=}"
      shift
      ;;
    --framework=*)
      FRAMEWORK="${1#--framework=}"
      shift
      ;;
    --default-kind=*)
      DEFAULT_KIND="${1#--default-kind=}"
      shift
      ;;
    --project-root=*)
      PROJECT_ROOT="${1#--project-root=}"
      shift
      ;;
    --mvn=*)
      MVN_BIN="${1#--mvn=}"
      shift
      ;;
    --)
      shift
      break
      ;;
    *)
      break
      ;;
  esac
done

if [ -z "$MANIFEST_OUT" ] && [ -z "$RESULTS_OUT" ]; then
  echo "veridger-maven: at least one of --manifest-out or --results-out is required" >&2
  exit 2
fi

set -- \
  "-Dveridger.project.root=$PROJECT_ROOT" \
  "-Dveridger.framework=$FRAMEWORK" \
  "-Dveridger.tool.name=veridger-maven-adapter" \
  "$@"

if [ -n "$DEFAULT_KIND" ]; then
  set -- "-Dveridger.defaultKind=$DEFAULT_KIND" "$@"
fi
if [ -n "$MANIFEST_OUT" ]; then
  set -- "-Dveridger.manifest.out=$MANIFEST_OUT" "$@"
fi
if [ -n "$RESULTS_OUT" ]; then
  set -- "-Dveridger.results.out=$RESULTS_OUT" "$@"
fi

exec "$MVN_BIN" test "$@"
