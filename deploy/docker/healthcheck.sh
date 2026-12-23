#!/bin/sh
# Succeeds when the server of this container answers /healthz. Both servers bind to 127.0.0.1 only and serve it on their main port;
# the CLI runs one command and ends, so it has nothing to answer.
set -eu

case "${VERIDGER_COMPONENT:-mcp-server}" in
    mcp-server) port="${SERVER_PORT:-8765}" ;;
    admin-web) port="${SERVER_PORT:-8865}" ;;
    cli) exit 0 ;;
    *) exit 1 ;;
esac

exec wget --no-proxy -q -O /dev/null -T 5 "http://127.0.0.1:${port}/healthz"
