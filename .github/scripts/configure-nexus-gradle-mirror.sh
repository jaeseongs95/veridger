#!/usr/bin/env bash
set -euo pipefail

if [ -z "${NEXUS_MIRROR_URL:-}" ] || [ -z "${NEXUS_MIRROR_USER:-}" ] || [ -z "${NEXUS_MIRROR_PASSWORD:-}" ]; then
  echo "Nexus Gradle mirror secrets not configured; using upstream repositories."
  exit 0
fi

gradle_home="${GRADLE_USER_HOME:-$HOME/.gradle}"
mkdir -p "$gradle_home/init.d"
cat <<'EOF' > "$gradle_home/init.d/nexus-mirror.gradle.kts"
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.artifacts.repositories.MavenArtifactRepository

val baseUrl = (System.getenv("NEXUS_MIRROR_URL") ?: "").trim().trimEnd('/')
val nexusUser = (System.getenv("NEXUS_MIRROR_USER") ?: "").trim()
val nexusPassword = (System.getenv("NEXUS_MIRROR_PASSWORD") ?: "").trim()

if (baseUrl.isNotEmpty() && nexusUser.isNotEmpty() && nexusPassword.isNotEmpty()) {
    val mavenMirrorUrl = "$baseUrl/repository/maven-public/"
    val gradlePluginsMirrorUrl = "$baseUrl/repository/gradle-plugins/"

    fun RepositoryHandler.rewriteToNexus() {
        all {
            if (this is MavenArtifactRepository) {
                val current = url.toString().trimEnd('/')
                val target = when (current) {
                    "https://repo.maven.apache.org/maven2",
                    "https://repo1.maven.org/maven2" -> mavenMirrorUrl
                    "https://plugins.gradle.org/m2" -> gradlePluginsMirrorUrl
                    else -> null
                }
                if (target != null) {
                    setUrl(target)
                    credentials {
                        username = nexusUser
                        password = nexusPassword
                    }
                }
            }
        }
    }

    gradle.settingsEvaluated {
        pluginManagement.repositories.rewriteToNexus()
        dependencyResolutionManagement.repositories.rewriteToNexus()
    }
    gradle.allprojects {
        buildscript.repositories.rewriteToNexus()
        repositories.rewriteToNexus()
    }
}
EOF
echo "Configured Gradle Nexus mirror init script at $gradle_home/init.d/nexus-mirror.gradle.kts"
