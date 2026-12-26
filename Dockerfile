# syntax=docker/dockerfile:1@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183
#
# Multi-stage container image for Veridger (mcp-server, admin-web, server-tool, and cli).
# The Dockerfile frontend and both base images are pinned by digest, so a build of one commit always starts from the same
# images. To take a newer base image, read the digest of its tag from the registry and change it here:
#   docker buildx imagetools inspect eclipse-temurin:25-jre-noble
#
# The packages of Gradle and of apt come from the public repositories, or from a package mirror when the build gets its address and
# login as the build secrets NEXUS_MIRROR_URL, NEXUS_MIRROR_USER, NEXUS_MIRROR_PASSWORD and, for apt, the name of its repository as
# NEXUS_MIRROR_APT_REPOSITORY. Only the two steps that download get them, as variables that no layer and no history holds. With
# --build-arg NEXUS_MIRROR_REQUIRED=true, as the image is published, a build that would go around the mirror stops.

ARG JDK_IMAGE=eclipse-temurin:25-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1
ARG JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb

FROM ${JDK_IMAGE} AS builder

WORKDIR /src

COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties lombok.config ./
COPY gradle ./gradle
COPY build-logic ./build-logic
COPY adapters ./adapters
COPY ledger-domain ./ledger-domain
COPY ledger-attestation ./ledger-attestation
COPY ledger-files ./ledger-files
COPY ledger-release ./ledger-release
COPY ledger-web ./ledger-web
COPY ledger-test-format ./ledger-test-format
COPY ledger-database ./ledger-database
COPY ledger-application ./ledger-application
COPY ledger-mcp-server ./ledger-mcp-server
COPY ledger-admin-web ./ledger-admin-web
COPY ledger-cli ./ledger-cli
COPY ledger-command-line ./ledger-command-line
COPY ledger-client-commands ./ledger-client-commands
COPY ledger-server-tool ./ledger-server-tool
COPY ledger-seed ./ledger-seed
COPY ledger-hook-client ./ledger-hook-client
COPY ledger-client-resident ./ledger-client-resident
COPY ledger-test-adapter ./ledger-test-adapter
COPY ledger-system-test ./ledger-system-test
COPY ledger-arch-checks ./ledger-arch-checks
COPY ledger-test-platform ./ledger-test-platform

# Tests run in CI against a dedicated database; the image build assembles only the four runtime JARs.
# No JDBC driver is bundled: operators supply and register their own driver JAR at runtime.
# Gradle writes the address of every repository into its caches, so the layer keeps the four JARs and nothing else of the build.
ARG NEXUS_MIRROR_REQUIRED=false
RUN --mount=type=secret,id=NEXUS_MIRROR_URL,env=NEXUS_MIRROR_URL \
    --mount=type=secret,id=NEXUS_MIRROR_USER,env=NEXUS_MIRROR_USER \
    --mount=type=secret,id=NEXUS_MIRROR_PASSWORD,env=NEXUS_MIRROR_PASSWORD \
    --mount=type=bind,source=.github/scripts/configure-nexus-gradle-mirror.sh,target=/mnt/configure-gradle.sh \
    bash /mnt/configure-gradle.sh \
    && chmod +x ./gradlew \
    && ./gradlew --no-daemon \
        :ledger-mcp-server:assemble \
        :ledger-admin-web:assemble \
        :ledger-server-tool:assemble \
        :ledger-cli:assemble \
    && mkdir -p /out \
    && cp ledger-mcp-server/build/libs/ledger-mcp-server.jar \
          ledger-admin-web/build/libs/ledger-admin-web.jar \
          ledger-server-tool/build/libs/ledger-server-tool.jar \
          ledger-cli/build/libs/ledger-cli.jar \
          /out/ \
    && cd / \
    && rm -rf /src "$HOME/.gradle"

FROM ${JRE_IMAGE} AS runtime

ARG VERIDGER_VERSION=0.0.0
ARG VERIDGER_REVISION=unknown
ARG VERIDGER_CREATED=unknown

LABEL org.opencontainers.image.title="Veridger" \
      org.opencontainers.image.description="Universal ledger for AI agent work (MCP server, admin web, server tool, and CLI)" \
      org.opencontainers.image.url="https://github.com/jaeseongs95/veridger" \
      org.opencontainers.image.source="https://github.com/jaeseongs95/veridger" \
      org.opencontainers.image.licenses="AGPL-3.0-or-later" \
      org.opencontainers.image.version="${VERIDGER_VERSION}" \
      org.opencontainers.image.revision="${VERIDGER_REVISION}" \
      org.opencontainers.image.created="${VERIDGER_CREATED}"

# The configuration of the mirror lies in memory: the image keeps the sources of its base.
ARG NEXUS_MIRROR_REQUIRED=false
RUN --mount=type=secret,id=NEXUS_MIRROR_URL,env=NEXUS_MIRROR_URL \
    --mount=type=secret,id=NEXUS_MIRROR_USER,env=NEXUS_MIRROR_USER \
    --mount=type=secret,id=NEXUS_MIRROR_PASSWORD,env=NEXUS_MIRROR_PASSWORD \
    --mount=type=secret,id=NEXUS_MIRROR_APT_REPOSITORY,env=NEXUS_MIRROR_APT_REPOSITORY \
    --mount=type=bind,source=.github/scripts/configure-nexus-apt-mirror.sh,target=/mnt/configure-apt.sh \
    --mount=type=tmpfs,target=/mnt/apt \
    sh /mnt/configure-apt.sh /etc/apt/sources.list.d/ubuntu.sources /mnt/apt \
    && export APT_CONFIG=/mnt/apt/apt.conf \
    && apt-get update \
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
COPY --chown=root:root --from=builder /out/ledger-server-tool.jar /opt/veridger/lib/ledger-server-tool.jar
COPY --chown=root:root --from=builder /out/ledger-cli.jar /opt/veridger/lib/ledger-cli.jar
COPY --chown=root:root deploy/docker/entrypoint.sh deploy/docker/healthcheck.sh /opt/veridger/bin/

RUN chmod 0444 /opt/veridger/lib/*.jar \
    && chmod 0555 /opt/veridger/bin/*.sh

ENV TZ=UTC \
    VERIDGER_COMPONENT=mcp-server

EXPOSE 8765 8865

STOPSIGNAL SIGTERM

USER 10001:10001

WORKDIR /var/lib/veridger

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD ["/opt/veridger/bin/healthcheck.sh"]

ENTRYPOINT ["/opt/veridger/bin/entrypoint.sh"]
