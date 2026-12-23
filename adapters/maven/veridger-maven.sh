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
# Maven ends without writing them, so a file of an earlier run never passes for this one. A path below a link, a UNC or
# device path and a path with white space at an edge are refused before anything is deleted, as the adapter refuses them.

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

# Refuses an output that may not be deleted. The text of the path is judged before any file is looked at.
check_output() {
  if [ -z "$1" ]; then
    return 0
  fi
  case "$1" in
    [[:space:][:cntrl:]]* | *[[:space:][:cntrl:]])
      echo "veridger-maven: white space or a control character at an edge of the output path: '$1'" >&2
      exit 2
      ;;
    [\\/][\\/]* | [\\/]'??' | [\\/]'??'[\\/]*)
      echo "veridger-maven: the output is a UNC or device path: $1" >&2
      exit 2
      ;;
  esac
  # the links above the current folder count for a relative path; pwd names the folder as it was entered
  case "$1" in
    [\\/]* | [A-Za-z]:[\\/]*) base="" ;;
    *) base="$(pwd)/" ;;
  esac
  refuse_link_above "$base$1"
  # a shell on Windows takes a backslash as a separator too
  refuse_link_above "$base$(printf '%s\n' "$1" | tr '\\' '/')"
  if [ -d "$1" ] && [ ! -L "$1" ]; then
    echo "veridger-maven: the output path is a directory: $1" >&2
    exit 2
  fi
}
check_output "$MANIFEST_OUT"
check_output "$RESULTS_OUT"
# Deletes the files of an earlier run; a link is removed itself, never followed.
for output in "$MANIFEST_OUT" "$RESULTS_OUT"; do
  if [ -n "$output" ]; then
    rm -f -- "$output"
  fi
done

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
