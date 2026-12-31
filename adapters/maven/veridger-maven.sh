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
# veridger-tests profile (pass -Pveridger-tests after --). It deletes the named files before Maven runs, lets Maven write files
# of names of this run beside them and moves those to the named paths, and fails when Maven ends without writing them, so a
# file of an earlier or another run never passes for this one. A path that the adapter refuses is
# refused here before anything is deleted: one below a link or a file, a UNC or device path, one with white space at an edge, a
# character that changes the direction of text, the name of a device or a colon that names no drive.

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

refuse() {
  echo "veridger-maven: $1" >&2
  exit 2
}

# Refuses a path with a link or a file among the folders above its end: what is deleted would be a file that the path does not
# name. A shell on Windows takes a backslash as a separator too, and only as it is written: it reads /Users as a folder of its own
# and \Users as the one of the drive.
refuse_link_or_file_above() {
  above="$1"
  while [ "${above%[\\/]*}" != "$above" ]; do
    above="${above%[\\/]*}"
    if [ -z "$above" ]; then
      return 0
    fi
    if [ -L "$above" ]; then
      refuse "the output path goes through a link: $above"
    fi
    if [ -e "$above" ] && [ ! -d "$above" ]; then
      refuse "the output path goes through a file: $above"
    fi
  done
}

# Refuses the text of a path as the adapter does (givenPaths in adapters/contract/manifest-vectors.json). The characters outside
# ASCII are compared as the bytes of their UTF-8 form, so that no locale decides what white space is.
check_text() {
  # the bytes with one space before, between and after them; od puts them into columns and lines
  bytes="$(printf ' %s ' "$(printf '%s' "$1" | od -An -v -tx1)" | tr '\n' ' ' | tr -s ' ')"
  case "$bytes" in
    " ") refuse "the output path cannot be checked: od gives no bytes" ;;
    " "[01]?" "* | " 20 "* | " 7f "* | " c2 "[89]?" "* | " c2 a0 "* | " e1 9a 80 "* | " e2 80 8"[0-9a]" "* | \
      " e2 80 a"[89]" "* | " e2 80 af "* | " e2 81 9f "* | " e3 80 80 "* | " ef bb bf "* | \
      *" "[01]?" " | *" 20 " | *" 7f " | *" c2 "[89]?" " | *" c2 a0 " | *" e1 9a 80 " | *" e2 80 8"[0-9a]" " | \
      *" e2 80 a"[89]" " | *" e2 80 af " | *" e2 81 9f " | *" e3 80 80 " | *" ef bb bf ")
      refuse "white space or a control character at an edge of the output path: '$1'"
      ;;
    *" d8 9c "* | *" e2 80 8"[ef]" "* | *" e2 80 a"[a-e]" "* | *" e2 81 a"[6-9]" "*)
      refuse "a character that changes the direction of text in the output path: $1"
      ;;
  esac
  case "$1" in
    [\\/][\\/]* | [\\/]'??' | [\\/]'??'[\\/]*)
      refuse "the output is a UNC or device path: $1"
      ;;
  esac
  rest="$1"
  case "$rest" in
    [ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz]:[\\/]*) rest="${rest#?:}" ;;
  esac
  case "$rest" in
    *:*) refuse "a colon that names no drive, or a path relative to one, in the output path: $1" ;;
  esac
  one="$(printf '\302\271')"
  two="$(printf '\302\262')"
  three="$(printf '\302\263')"
  while [ -n "$rest" ]; do
    name="${rest%%[\\/]*}"
    case "$rest" in
      *[\\/]*) rest="${rest#*[\\/]}" ;;
      *) rest="" ;;
    esac
    # Windows leaves out what follows a dot and the spaces before it
    name="${name%%.*}"
    while [ "${name% }" != "$name" ]; do
      name="${name% }"
    done
    case "$name" in
      [Cc][Oo][Nn] | [Pp][Rr][Nn] | [Aa][Uu][Xx] | [Nn][Uu][Ll] | [Cc][Oo][Nn][Ii][Nn]'$' | [Cc][Oo][Nn][Oo][Uu][Tt]'$' | \
        [Cc][Ll][Oo][Cc][Kk]'$' | [Cc][Oo][Mm][0123456789] | [Ll][Pp][Tt][0123456789] | \
        [Cc][Oo][Mm]"$one" | [Cc][Oo][Mm]"$two" | [Cc][Oo][Mm]"$three" | \
        [Ll][Pp][Tt]"$one" | [Ll][Pp][Tt]"$two" | [Ll][Pp][Tt]"$three")
        refuse "the name of a device in the output path: $1"
        ;;
    esac
  done
}

# Refuses an output that may not be deleted. The text of the path is judged before any file is looked at.
check_output() {
  if [ -z "$1" ]; then
    return 0
  fi
  check_text "$1"
  # the links above the current folder count for a relative path; pwd names the folder as it was entered
  case "$1" in
    [\\/]* | [A-Za-z]:[\\/]*) base="" ;;
    *) base="$(pwd)/" ;;
  esac
  refuse_link_or_file_above "$base$1"
  if [ -d "$1" ] && [ ! -L "$1" ]; then
    refuse "the output path is a directory: $1"
  fi
}
check_output "$MANIFEST_OUT"
check_output "$RESULTS_OUT"

# Maven writes to names that are of this run alone, so that a file which another run puts at a named path never passes for
# the one of this run.
run_id="$$-$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
MANIFEST_RUN=""
RESULTS_RUN=""
own_name() {
  own="$1"
  while [ "${own%[\\/]}" != "$own" ]; do
    own="${own%[\\/]}"
  done
  own="$own.run-$run_id-$2"
  if [ -e "$own" ] || [ -L "$own" ]; then
    refuse "the file of this run exists already: $own"
  fi
}
if [ -n "$MANIFEST_OUT" ]; then
  own_name "$MANIFEST_OUT" manifest
  MANIFEST_RUN="$own"
fi
if [ -n "$RESULTS_OUT" ]; then
  own_name "$RESULTS_OUT" results
  RESULTS_RUN="$own"
fi
# What is left of the names of this run, such as the lock files of the adapter, which no run uses again.
remove_run_files() {
  for own in "$MANIFEST_RUN" "$RESULTS_RUN"; do
    if [ -n "$own" ]; then
      rm -f -- "$own" "$own.lock" || :
    fi
  done
}
trap remove_run_files EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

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
  set -- "-Dveridger.manifest.out=$MANIFEST_RUN" "$@"
fi
if [ -n "$RESULTS_OUT" ]; then
  set -- "-Dveridger.results.out=$RESULTS_RUN" "$@"
fi

rc=0
"$MVN_BIN" test "$@" || rc=$?
# The run passes only with files of its own, which are moved to the named paths also when tests failed: a link in the place of
# one stands for a file somewhere else.
missing=0
assert_written() {
  if [ -z "$2" ]; then
    return 0
  fi
  if [ -L "$3" ]; then
    echo "veridger-maven: expected $1 output is a link, not a file: $2" >&2
    missing=1
  elif [ ! -f "$3" ]; then
    echo "veridger-maven: expected $1 output was not created: $2 (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)" >&2
    missing=1
  else
    # a link that another put at the path is removed itself: a move would go into the folder behind it
    if [ -L "$2" ]; then
      rm -f -- "$2" || missing=1
    fi
    if [ -d "$2" ]; then
      echo "veridger-maven: the output path is a directory: $2" >&2
      missing=1
    else
      mv -f -- "$3" "$2" || missing=1
    fi
  fi
}
assert_written manifest "$MANIFEST_OUT" "$MANIFEST_RUN"
assert_written results "$RESULTS_OUT" "$RESULTS_RUN"
if [ "$rc" -ne 0 ]; then
  exit "$rc"
fi
exit "$missing"
