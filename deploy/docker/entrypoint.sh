#!/bin/sh
set -eu

# Keep newly created runtime files (attachments, OAuth signing keys, temp files) owner-only.
umask 077

LIB_DIR="/opt/veridger/lib"
ETC_DIR="/etc/veridger"
SECRETS_DIR="/run/secrets"

fail() {
    printf 'veridger-entrypoint: %s\n' "$1" >&2
    exit 2
}

if [ "$#" -gt 0 ]; then
    case "$1" in
        mcp-server|admin-web|server-tool|cli)
            COMPONENT="$1"
            shift
            ;;
        *)
            COMPONENT="${VERIDGER_COMPONENT:-mcp-server}"
            ;;
    esac
else
    COMPONENT="${VERIDGER_COMPONENT:-mcp-server}"
fi

# The registration of the JDBC driver is read from ETC_DIR and then from ETC_DIR/driver-state, which wins: the first file is
# where versions before 4.3.1 wrote it, and it stays listed so an installation that was not registered again still starts.
case "$COMPONENT" in
    mcp-server)
        JAR="${LIB_DIR}/ledger-mcp-server.jar"
        DEFAULT_CONFIG_IMPORT="optional:file:${ETC_DIR}/application.yaml,optional:file:${ETC_DIR}/mcp.yaml,optional:file:${ETC_DIR}/local.yaml,optional:file:${ETC_DIR}/jdbc-driver.yaml,optional:file:${ETC_DIR}/driver-state/jdbc-driver.yaml,optional:configtree:${SECRETS_DIR}/common/,optional:configtree:${SECRETS_DIR}/mcp/"
        if [ -z "${SPRING_CONFIG_IMPORT+x}" ]; then
            SPRING_CONFIG_IMPORT="$DEFAULT_CONFIG_IMPORT"
            export SPRING_CONFIG_IMPORT
        fi
        ;;
    admin-web)
        JAR="${LIB_DIR}/ledger-admin-web.jar"
        DEFAULT_CONFIG_IMPORT="optional:file:${ETC_DIR}/application.yaml,optional:file:${ETC_DIR}/admin.yaml,optional:file:${ETC_DIR}/local.yaml,optional:file:${ETC_DIR}/jdbc-driver.yaml,optional:file:${ETC_DIR}/driver-state/jdbc-driver.yaml,optional:configtree:${SECRETS_DIR}/common/,optional:configtree:${SECRETS_DIR}/admin/"
        if [ -z "${SPRING_CONFIG_IMPORT+x}" ]; then
            SPRING_CONFIG_IMPORT="$DEFAULT_CONFIG_IMPORT"
            export SPRING_CONFIG_IMPORT
        fi
        ;;
    server-tool|cli)
        JAR="${LIB_DIR}/ledger-${COMPONENT}.jar"
        if [ -z "${LEDGER_SECRETS_HOME+x}" ]; then
            LEDGER_SECRETS_HOME="$ETC_DIR"
            export LEDGER_SECRETS_HOME
        fi
        if [ -z "${LEDGER_SECRETS_DIRECTORY+x}" ]; then
            LEDGER_SECRETS_DIRECTORY="$SECRETS_DIR"
            export LEDGER_SECRETS_DIRECTORY
        fi
        ;;
    *)
        fail "VERIDGER_COMPONENT must be mcp-server, admin-web, server-tool, or cli"
        ;;
esac

[ -r "$JAR" ] || fail "runtime JAR is missing or unreadable: $JAR"

# The servers and the server tool are also in the image as extracted programs with an AOT cache, which start sooner.
RUN_DIR="${LIB_DIR}/run/${COMPONENT}"
AOT_CACHE=""
if [ -r "${RUN_DIR}/${JAR##*/}" ]; then
    JAR="${RUN_DIR}/${JAR##*/}"
    if [ -r "${RUN_DIR}/app.aot" ]; then
        AOT_CACHE="${RUN_DIR}/app.aot"
    fi
fi

# The command line is built from its end to its start, each word as one quoted argument: the defaults of the component, then the
# words of JAVA_OPTS (separated by white space, taken literally: no quoting and no file name patterns), then the jar and its
# arguments. A JAVA_OPTS word comes after the defaults, so it wins over a default of the same option.
# Do not pass secrets in JAVA_OPTS or command arguments; mount them under /run/secrets instead.
set -- -jar "$JAR" "$@"
REMAINING_OPTS="${JAVA_OPTS:-}"
while [ -n "$REMAINING_OPTS" ]; do
    LAST_WORD="${REMAINING_OPTS##*[[:space:]]}"
    if [ -n "$LAST_WORD" ]; then
        set -- "$LAST_WORD" "$@"
        REMAINING_OPTS="${REMAINING_OPTS%"$LAST_WORD"}"
    else
        REMAINING_OPTS="${REMAINING_OPTS%?}"
    fi
done
# a cache that the JVM refuses is reported on the standard error, never on the standard output of the program
if [ -n "$AOT_CACHE" ]; then
    set -- "-XX:AOTCache=$AOT_CACHE" -Xlog:disable -Xlog:all=warning:stderr "$@"
fi
case "$COMPONENT" in
    cli)
        # A command such as mcp-check runs in the client program, which keeps its files in the home folder. The user of the image
        # has none, and the root file system is read-only; the program ends with the container.
        set -- -XX:TieredStopAtLevel=1 -Duser.home=/tmp/veridger-cli "$@"
        ;;
    # a command lives for seconds: the second compiler tier never pays back what it compiles
    server-tool) set -- -XX:TieredStopAtLevel=1 "$@" ;;
    *) set -- -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1 "$@" ;;
esac
set -- -Duser.timezone=UTC "$@"

case "$COMPONENT" in
    server-tool|cli) STDIN_FILE="${VERIDGER_CLI_STDIN_FILE:-}" ;;
    *) STDIN_FILE="" ;;
esac
if [ -n "$STDIN_FILE" ]; then
    case "$STDIN_FILE" in
        "${SECRETS_DIR}/"*) ;;
        *) fail "VERIDGER_CLI_STDIN_FILE must reside under ${SECRETS_DIR}/" ;;
    esac
    case "$STDIN_FILE" in
        *'/../'*|*'/..') fail "VERIDGER_CLI_STDIN_FILE must not contain parent traversal" ;;
    esac
    [ ! -L "$STDIN_FILE" ] || fail "VERIDGER_CLI_STDIN_FILE must not be a symbolic link"
    REAL_STDIN=$(readlink -f -- "$STDIN_FILE") || fail "VERIDGER_CLI_STDIN_FILE could not be resolved"
    case "$REAL_STDIN" in
        "${SECRETS_DIR}/"*) ;;
        *) fail "VERIDGER_CLI_STDIN_FILE must resolve inside ${SECRETS_DIR}/" ;;
    esac
    [ -f "$REAL_STDIN" ] && [ -r "$REAL_STDIN" ] || fail "VERIDGER_CLI_STDIN_FILE is missing or unreadable"
    exec java "$@" < "$REAL_STDIN"
fi

exec java "$@"
