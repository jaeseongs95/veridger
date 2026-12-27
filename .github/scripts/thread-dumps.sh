#!/usr/bin/env bash
# Writes the threads of every Java program of this account to standard output after a number of minutes.
#
#   thread-dumps.sh <minutes>
#
# A job that is stopped by its time limit has ended its programs before the next step runs, and then nobody can tell what a test
# was waiting for. The job starts this script in the background a little before its limit, and shows the file when it did not end well.
set -euo pipefail

sleep "$(("$1" * 60))"
date -u +'%Y-%m-%dT%H:%M:%SZ'
jcmd -l | while read -r process _; do
  echo "== process $process"
  # one that ended since the list was made has no threads
  jcmd "$process" Thread.print -l || true
done
