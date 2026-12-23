#!/usr/bin/env sh
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper for the Veridger JUnit 5 test client adapter.
# Injects Veridger system properties into Surefire/Failsafe and never performs network calls itself.
#
# Usage:
#   veridger-maven.sh [--manifest-out=<file>] [--results-out=<file>] [--framework=<name>]
#                     [--suite=<name>] [--variant=<name>] [--project-root=<dir>] [--mvn=<binary>]
#                     [--] [extra mvn args...]
# Every top-level test class states the kind of its tests with @VeridgerKind; without it no manifest is written.
# --suite names the suite of the files (the framework when it is not given): two manifests of one project need different
# suites. --variant names the environment of the run when the same tests run in several ones, such as ubuntu and windows.
# The wrapper only passes the settings: the adapter must be on the Maven test class path, for example with the
# veridger-tests profile (pass -Pveridger-tests after --). It deletes the named files before Maven runs and fails when
# Maven ends without writing them, so a file of an earlier run never passes for this one. A path below a link is refused
# before anything is deleted, as the adapter refuses to write there.

set -eu

MANIFEST_OUT=""
RESULTS_OUT=""
FRAMEWORK="junit5"
SUITE=""
VARIANT=""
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
    --suite=*)
      SUITE="${1#--suite=}"
      shift
      ;;
    --variant=*)
      VARIANT="${1#--variant=}"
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

# Refuses a path with a link among the folders above its end: what is deleted would be a file behind the link.
refuse_link_above() {
  above="$1"
  while [ "${above%/*}" != "$above" ]; do
    above="${above%/*}"
    if [ -n "$above" ] && [ -L "$above" ]; then
      echo "veridger-maven: the output path goes through a link: $above" >&2
      exit 2
    fi
  done
}

# Deletes the file of an earlier run (a link is removed, never followed); a directory in its place is refused.
clear_output() {
  if [ -n "$1" ]; then
    refuse_link_above "$1"
    # a shell on Windows takes a backslash as a separator too
    refuse_link_above "$(printf '%s\n' "$1" | tr '\\' '/')"
    if [ -d "$1" ] && [ ! -L "$1" ]; then
      echo "veridger-maven: the output path is a directory: $1" >&2
      exit 2
    fi
    rm -f -- "$1"
  fi
}
clear_output "$MANIFEST_OUT"
clear_output "$RESULTS_OUT"

set -- \
  "-Dveridger.project.root=$PROJECT_ROOT" \
  "-Dveridger.framework=$FRAMEWORK" \
  "-Dveridger.tool.name=veridger-maven-adapter" \
  "$@"

if [ -n "$SUITE" ]; then
  set -- "-Dveridger.suite=$SUITE" "$@"
fi
if [ -n "$VARIANT" ]; then
  set -- "-Dveridger.variant=$VARIANT" "$@"
fi
if [ -n "$MANIFEST_OUT" ]; then
  set -- "-Dveridger.manifest.out=$MANIFEST_OUT" "$@"
fi
if [ -n "$RESULTS_OUT" ]; then
  set -- "-Dveridger.results.out=$RESULTS_OUT" "$@"
fi

rc=0
"$MVN_BIN" test "$@" || rc=$?
if [ "$rc" -ne 0 ]; then
  exit "$rc"
fi
if [ -n "$MANIFEST_OUT" ] && [ ! -f "$MANIFEST_OUT" ]; then
  echo "veridger-maven: expected manifest output was not created: $MANIFEST_OUT (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)" >&2
  exit 1
fi
if [ -n "$RESULTS_OUT" ] && [ ! -f "$RESULTS_OUT" ]; then
  echo "veridger-maven: expected results output was not created: $RESULTS_OUT (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)" >&2
  exit 1
fi
exit 0
