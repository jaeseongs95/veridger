# syntax=docker/dockerfile:1
#
# Multi-stage container image for Veridger (mcp-server, admin-web, and cli).
# To pin immutable base digests for reproducible builds, override JDK_IMAGE and JRE_IMAGE:
#   docker build \
#     --build-arg JDK_IMAGE=eclipse-temurin:25-jdk-noble@sha256:<digest> \
#     --build-arg JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:<digest> \
#     -t veridger:<version> .

ARG JDK_IMAGE=eclipse-temurin:25-jdk-noble
ARG JRE_IMAGE=eclipse-temurin:25-jre-noble

FROM ${JDK_IMAGE} AS builder

WORKDIR /src

COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY build-logic ./build-logic
COPY adapters ./adapters
COPY ledger-domain ./ledger-domain
COPY ledger-attestation ./ledger-attestation
COPY ledger-files ./ledger-files
COPY ledger-release ./ledger-release
COPY ledger-web ./ledger-web
COPY ledger-database ./ledger-database
COPY ledger-application ./ledger-application
COPY ledger-mcp-server ./ledger-mcp-server
COPY ledger-admin-web ./ledger-admin-web
COPY ledger-cli ./ledger-cli
COPY ledger-seed ./ledger-seed
COPY ledger-hook-client ./ledger-hook-client
COPY ledger-client-hook ./ledger-client-hook
COPY ledger-test-adapter ./ledger-test-adapter
COPY ledger-system-test ./ledger-system-test
COPY ledger-arch-checks ./ledger-arch-checks
COPY ledger-test-platform ./ledger-test-platform

# Tests run in CI against a dedicated database; the image build assembles only the three runtime JARs.
# No JDBC driver is bundled: operators supply and register their own driver JAR at runtime.
RUN chmod +x ./gradlew \
    && ./gradlew --no-daemon \
        :ledger-mcp-server:assemble \
        :ledger-admin-web:assemble \
        :ledger-cli:assemble \
    && mkdir -p /out \
    && cp ledger-mcp-server/build/libs/ledger-mcp-server.jar \
          ledger-admin-web/build/libs/ledger-admin-web.jar \
          ledger-cli/build/libs/ledger-cli.jar \
          /out/

FROM ${JRE_IMAGE} AS runtime

ARG VERIDGER_VERSION=0.0.0
ARG VERIDGER_REVISION=unknown
ARG VERIDGER_CREATED=unknown

LABEL org.opencontainers.image.title="Veridger" \
      org.opencontainers.image.description="Universal ledger for AI agent work (MCP server, admin web, and CLI)" \
      org.opencontainers.image.url="https://github.com/jaeseongs95/veridger" \
      org.opencontainers.image.source="https://github.com/jaeseongs95/veridger" \
      org.opencontainers.image.licenses="AGPL-3.0-or-later" \
      org.opencontainers.image.version="${VERIDGER_VERSION}" \
      org.opencontainers.image.revision="${VERIDGER_REVISION}" \
      org.opencontainers.image.created="${VERIDGER_CREATED}"

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates tzdata wget \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 -r veridger \
    && useradd -u 10001 -g veridger -r -M -s /usr/sbin/nologin veridger \
    && install -d -o root -g root -m 0755 \
        /opt/veridger/lib \
        /opt/veridger/bin \
        /run/secrets \
        /run/secrets/common \
        /run/secrets/mcp \
        /run/secrets/admin \
    && install -d -o root -g veridger -m 0750 /etc/veridger \
    && install -d -o root -g veridger -m 0755 /etc/veridger/drivers \
    && install -d -o veridger -g veridger -m 0750 /etc/veridger/driver-state \
    && install -d -o veridger -g veridger -m 0700 \
        /var/lib/veridger \
        /var/lib/veridger/attachments \
        /var/lib/veridger/keys \
        /var/lib/veridger/oauth-keys

COPY --chown=root:root --from=builder /out/ledger-mcp-server.jar /opt/veridger/lib/ledger-mcp-server.jar
COPY --chown=root:root --from=builder /out/ledger-admin-web.jar /opt/veridger/lib/ledger-admin-web.jar
COPY --chown=root:root --from=builder /out/ledger-cli.jar /opt/veridger/lib/ledger-cli.jar
COPY --chown=root:root deploy/docker/entrypoint.sh /opt/veridger/bin/entrypoint.sh

RUN chmod 0444 /opt/veridger/lib/*.jar \
    && chmod 0555 /opt/veridger/bin/entrypoint.sh

ENV TZ=UTC \
    VERIDGER_COMPONENT=mcp-server

EXPOSE 8765 8865

STOPSIGNAL SIGTERM

USER 10001:10001

WORKDIR /var/lib/veridger

# Both servers bind to 127.0.0.1 only and serve /healthz on their main server port.
HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD ["sh", "-c", "case \"${VERIDGER_COMPONENT:-mcp-server}\" in mcp-server) port=\"${SERVER_PORT:-8765}\";; admin-web) port=\"${SERVER_PORT:-8865}\";; cli) exit 0;; *) exit 1;; esac; wget -q -O /dev/null -T 5 \"http://127.0.0.1:${port}/healthz\""]

ENTRYPOINT ["/opt/veridger/bin/entrypoint.sh"]
