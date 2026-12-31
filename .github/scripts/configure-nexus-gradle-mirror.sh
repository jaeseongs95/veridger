#!/usr/bin/env bash
# Lets Gradle take its libraries and plugins from the package mirror. Without the three secrets, as in a fork or in an image that
# somebody builds from a clone, Gradle keeps the public repositories. A build that is published sets NEXUS_MIRROR_REQUIRED=true:
# it then stops when a secret is missing here or in the environment of Gradle, and at every repository that is not on the mirror.
set -euo pipefail

if [ -z "${NEXUS_MIRROR_URL:-}" ] || [ -z "${NEXUS_MIRROR_USER:-}" ] || [ -z "${NEXUS_MIRROR_PASSWORD:-}" ]; then
  if [ "${NEXUS_MIRROR_REQUIRED:-}" = true ]; then
    echo "This build takes the packages of Gradle from the package mirror alone. Set NEXUS_MIRROR_URL, NEXUS_MIRROR_USER and" \
      "NEXUS_MIRROR_PASSWORD." >&2
    exit 1
  fi
  echo "Nexus Gradle mirror secrets not configured; using upstream repositories."
  exit 0
fi

# The login goes over https alone. The address is not printed.
url="${NEXUS_MIRROR_URL#"${NEXUS_MIRROR_URL%%[![:space:]]*}"}"
case "$url" in
  https://?*) ;;
  *)
    echo "The address of the Nexus mirror is no https address." >&2
    exit 1
    ;;
esac

# On a runner the log is public. An image build has neither the variable nor the other script: its workflow hides the address.
if [ "${GITHUB_ACTIONS:-}" = true ]; then
  bash "$(dirname "$0")/hide-nexus-mirror.sh"
fi

gradle_home="${GRADLE_USER_HOME:-$HOME/.gradle}"
mkdir -p "$gradle_home/init.d"
cat <<'EOF' > "$gradle_home/init.d/nexus-mirror.gradle.kts"
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.artifacts.repositories.MavenArtifactRepository

// An object of its own that holds nothing: Gradle gives each project a copy of its action, apart from the script and the other projects.
object NexusMirror {
    private fun setting(name: String) = (System.getenv(name) ?: "").trim()

    val required get() = System.getenv("NEXUS_MIRROR_REQUIRED") == "true"
    val configured
        get() = listOf("NEXUS_MIRROR_URL", "NEXUS_MIRROR_USER", "NEXUS_MIRROR_PASSWORD").all { setting(it).isNotEmpty() }

    // The rule holds for a repository that is added later too, so also for the plugin portal, which Gradle adds by itself.
    fun rewrite(repositories: RepositoryHandler) {
        val baseUrl = setting("NEXUS_MIRROR_URL").trimEnd('/')
        val mavenMirrorUrl = "$baseUrl/repository/maven-public/"
        val gradlePluginsMirrorUrl = "$baseUrl/repository/gradle-plugins/"
        repositories.all {
            var onMirror = false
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
                        username = setting("NEXUS_MIRROR_USER")
                        password = setting("NEXUS_MIRROR_PASSWORD")
                    }
                }
                onMirror = target != null || "$current/" == mavenMirrorUrl || "$current/" == gradlePluginsMirrorUrl
            }
            if (required && !onMirror) {
                throw GradleException("The repository '$name' is not on the package mirror, and this build takes its packages from there alone.")
            }
        }
    }
}

if (NexusMirror.required && !NexusMirror.configured) {
    throw GradleException("This build takes its packages from the package mirror alone, and Gradle got no address or login of it.")
}
if (NexusMirror.configured) {
    gradle.beforeSettings {
        NexusMirror.rewrite(buildscript.repositories)
        NexusMirror.rewrite(pluginManagement.repositories)
        NexusMirror.rewrite(dependencyResolutionManagement.repositories)
    }
    gradle.lifecycle.beforeProject {
        NexusMirror.rewrite(buildscript.repositories)
        NexusMirror.rewrite(repositories)
    }
}
EOF
echo "Configured Gradle Nexus mirror init script at $gradle_home/init.d/nexus-mirror.gradle.kts"
