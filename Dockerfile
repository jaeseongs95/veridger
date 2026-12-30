# syntax=docker/dockerfile:1@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183
#
# Multi-stage container image for Veridger (mcp-server, admin-web, server-tool, and cli).
# The Dockerfile frontend and the three base images (JDK, Node.js and JRE) are pinned by digest, so a build of one commit
# always starts from the same images. To take a newer base image, read the digest of its tag from the registry and change it here:
#   docker buildx imagetools inspect eclipse-temurin:25-jre-noble
#
# The packages of Gradle and of npm (the pages of the admin web) come from the public repositories, or from a package mirror when the build gets its address and login as
# the build secrets NEXUS_MIRROR_URL, NEXUS_MIRROR_USER and NEXUS_MIRROR_PASSWORD. Only the step that downloads gets them, as
# variables that no layer and no history holds. With --build-arg NEXUS_MIRROR_REQUIRED=true, as the image is published, a build
# that would go around the mirror stops. The image installs no package of the distribution: it has those of its base image.

ARG JDK_IMAGE=eclipse-temurin:25-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1
ARG NODE_IMAGE=node:24-bookworm-slim@sha256:57701ab7c5e907b8a28c043c4ae5dad66156fc2016bc05602f07d688cf2c0202
ARG JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb

FROM ${NODE_IMAGE} AS node

FROM ${JDK_IMAGE} AS builder

# Node.js and npm bundle the pages of the admin web; nothing of them reaches the image.
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/npm
RUN ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm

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
# Gradle writes the address of every repository into its caches, and npm the login into its settings, so the layer keeps the four JARs and nothing else of the build.
ARG NEXUS_MIRROR_REQUIRED=false
ENV GRADLE_USER_HOME=/root/.gradle
ENV NPM_CONFIG_USERCONFIG=/root/npm-mirror.npmrc
RUN --mount=type=secret,id=NEXUS_MIRROR_URL,env=NEXUS_MIRROR_URL \
    --mount=type=secret,id=NEXUS_MIRROR_USER,env=NEXUS_MIRROR_USER \
    --mount=type=secret,id=NEXUS_MIRROR_PASSWORD,env=NEXUS_MIRROR_PASSWORD \
    --mount=type=bind,source=.github/scripts/configure-nexus-gradle-mirror.sh,target=/mnt/configure-gradle.sh \
    --mount=type=bind,source=.github/scripts/configure-nexus-npm-mirror.sh,target=/mnt/configure-npm.sh \
    bash /mnt/configure-gradle.sh \
    && sh /mnt/configure-npm.sh \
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
    && rm -rf /src "$GRADLE_USER_HOME" "$NPM_CONFIG_USERCONFIG" /root/.npm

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

RUN groupadd -g 10001 -r veridger \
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

# Each server and the server tool once more as an extracted program with the AOT cache of a training start on this JRE. A server
# has no database here and stops before it is up, so its cache holds what the start reached until then; an image without a cache
# starts all the same.
RUN cd /tmp \
    && for component in mcp-server admin-web server-tool; do \
        run="/opt/veridger/lib/run/$component"; \
        case "$component" in \
            server-tool) options=""; arguments="--help" ;; \
            *) options="-Dspring.context.exit=onRefresh"; arguments="" ;; \
        esac; \
        java -Djarmode=tools -jar "/opt/veridger/lib/ledger-$component.jar" extract --destination "$run" || exit 1; \
        java -Duser.timezone=UTC -XX:TieredStopAtLevel=1 -XX:AOTCacheOutput="$run/app.aot" $options \
            -jar "$run/ledger-$component.jar" $arguments > /dev/null 2>&1 || true; \
    done \
    && chmod -R a-w,a+rX /opt/veridger/lib/run

ENV TZ=UTC \
    VERIDGER_COMPONENT=mcp-server

EXPOSE 8765 8865

STOPSIGNAL SIGTERM

USER 10001:10001

WORKDIR /var/lib/veridger

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD ["/opt/veridger/bin/healthcheck.sh"]

ENTRYPOINT ["/opt/veridger/bin/entrypoint.sh"]
