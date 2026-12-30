#!/bin/sh
# Hides the address of the package mirror in the log of a job (hide-address.sh). The scripts that configure the mirror for
# Gradle and pip run it on a runner; a workflow that builds an image runs it by itself, because the runner does not read the
# output of an image build for commands, and finds it under this name in the checkout of the tag that it builds. It checks
# nothing: the scripts that configure the mirror refuse a login that is not complete.
set -eu

HIDE_ADDRESS="${NEXUS_MIRROR_URL:-}" exec sh "$(dirname "$0")/hide-address.sh"
