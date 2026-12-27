#!/usr/bin/env bash
# Puts the three packages of the test SDK into a folder: the jar of the JUnit adapter, the npm package of the JavaScript adapter and
# the wheel of the pytest plugin. It runs in the root of the repository after the jar is built. The wheel is built with the pinned
# setuptools of pytest-requirements.txt and not with one that pip would choose at that moment.
#
# pack-test-sdks.sh <folder>
set -euo pipefail

target="$(cd "$1" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf -- "$stage"' EXIT

cp ledger-test-adapter/build/libs/ledger-test-adapter.jar "$target/"

# both packages carry the license, which the repository has once, in its root
cp -R adapters/js adapters/pytest "$stage/"
cp LICENSE "$stage/js/"
cp LICENSE "$stage/pytest/"

(cd "$stage/js" && npm pack --ignore-scripts --pack-destination "$target")

python -m pip --disable-pip-version-check install --require-hashes -r .github/scripts/pytest-requirements.txt
python -m pip --disable-pip-version-check wheel --no-deps --no-index --no-build-isolation --wheel-dir "$target" "$stage/pytest"
