#!/bin/bash
# Succeeds when the server of this container answers /healthz. Both servers bind to 127.0.0.1 only and serve it on their main port;
# the server tool and the CLI run one command and end, so they have nothing to answer.
set -eu

PROC_DIR="/proc"
LIB_DIR="/opt/veridger/lib"

# The entry point takes the component from its first argument before it takes it from the variable, and an argument is not visible
# here. So the JAR of a running process names the component; the variable names it as long as none runs. A server comes last, and
# so wins over a command that somebody runs beside it. The JAR is the word after the first "-jar": what follows are its arguments.
declare -A running=()
for file in "$PROC_DIR"/[0-9]*/cmdline; do
    # a process that has just ended has no command line any more
    { mapfile -d '' -t words < "$file"; } 2> /dev/null || continue
    for ((i = 1; i < ${#words[@]}; i++)); do
        if [[ "${words[i - 1]}" == -jar ]]; then
            running["x${words[i]}"]=1
            break
        fi
    done
done
component="${VERIDGER_COMPONENT:-mcp-server}"
for name in cli server-tool admin-web mcp-server; do
    if [[ -n "${running["x$LIB_DIR/ledger-$name.jar"]:-}${running["x$LIB_DIR/run/$name/ledger-$name.jar"]:-}" ]]; then
        component="$name"
    fi
done

case "$component" in
    mcp-server) port="${SERVER_PORT:-8765}" ;;
    admin-web) port="${SERVER_PORT:-8865}" ;;
    server-tool|cli) exit 0 ;;
    *) exit 1 ;;
esac

# Bash opens the connection itself, so the image needs no other program for it, and no proxy of the environment is asked. A
# connection that nobody accepts ends with the time that the image gives this check, which is then a failed one.
exec 3<> "/dev/tcp/127.0.0.1/$port"
printf 'GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:%s\r\nConnection: close\r\n\r\n' "$port" >&3
IFS= read -r -t 4 status <&3 || exit 1
[[ "$status" =~ ^HTTP/1\.[01][[:space:]]200([[:space:]]|$) ]]
