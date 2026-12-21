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
        mcp-server|admin-web|cli)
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

case "$COMPONENT" in
    mcp-server)
        JAR="${LIB_DIR}/ledger-mcp-server.jar"
        DEFAULT_CONFIG_IMPORT="optional:file:${ETC_DIR}/application.yaml,optional:file:${ETC_DIR}/mcp.yaml,optional:file:${ETC_DIR}/local.yaml,optional:file:${ETC_DIR}/jdbc-driver.yaml,optional:file:${ETC_DIR}/driver-state/jdbc-driver.yaml,optional:configtree:${SECRETS_DIR}/common/,optional:configtree:${SECRETS_DIR}/mcp/"
        if [ -z "${SPRING_CONFIG_IMPORT+x}" ]; then
            SPRING_CONFIG_IMPORT="$DEFAULT_CONFIG_IMPORT"
            export SPRING_CONFIG_IMPORT
        fi
        DEFAULT_JVM_OPTS="-Duser.timezone=UTC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1"
        ;;
    admin-web)
        JAR="${LIB_DIR}/ledger-admin-web.jar"
        DEFAULT_CONFIG_IMPORT="optional:file:${ETC_DIR}/application.yaml,optional:file:${ETC_DIR}/admin.yaml,optional:file:${ETC_DIR}/local.yaml,optional:file:${ETC_DIR}/jdbc-driver.yaml,optional:file:${ETC_DIR}/driver-state/jdbc-driver.yaml,optional:configtree:${SECRETS_DIR}/common/,optional:configtree:${SECRETS_DIR}/admin/"
        if [ -z "${SPRING_CONFIG_IMPORT+x}" ]; then
            SPRING_CONFIG_IMPORT="$DEFAULT_CONFIG_IMPORT"
            export SPRING_CONFIG_IMPORT
        fi
        DEFAULT_JVM_OPTS="-Duser.timezone=UTC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1"
        ;;
    cli)
        JAR="${LIB_DIR}/ledger-cli.jar"
        if [ -z "${LEDGER_SECRETS_HOME+x}" ]; then
            LEDGER_SECRETS_HOME="$ETC_DIR"
            export LEDGER_SECRETS_HOME
        fi
        if [ -z "${LEDGER_SECRETS_DIRECTORY+x}" ]; then
            LEDGER_SECRETS_DIRECTORY="$SECRETS_DIR"
            export LEDGER_SECRETS_DIRECTORY
        fi
        DEFAULT_JVM_OPTS="-Duser.timezone=UTC"
        ;;
    *)
        fail "VERIDGER_COMPONENT must be mcp-server, admin-web, or cli"
        ;;
esac

[ -r "$JAR" ] || fail "runtime JAR is missing or unreadable: $JAR"

# Disable glob expansion so optional JAVA_OPTS words cannot match filesystem paths.
# Do not pass secrets in JAVA_OPTS or command arguments; mount them under /run/secrets instead.
set -f
# shellcheck disable=SC2086
set -- $DEFAULT_JVM_OPTS ${JAVA_OPTS:-} -jar "$JAR" "$@"
set +f

if [ "$COMPONENT" = "cli" ] && [ -n "${VERIDGER_CLI_STDIN_FILE:-}" ]; then
    STDIN_FILE="$VERIDGER_CLI_STDIN_FILE"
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
