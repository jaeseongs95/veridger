// SPDX-License-Identifier: AGPL-3.0-or-later
// Uploads a ledger-test-adapter.jar that is built already to one Maven repository, byte for byte. It compiles nothing and has no
// dependency. .github/scripts/publish-test-sdk.sh runs it and gives everything in the environment.
plugins {
    `maven-publish`
}

fun setting(name: String) = providers.environmentVariable(name).get()

publishing {
    publications.create<MavenPublication>("testAdapter") {
        groupId = "org.veridger"
        artifactId = "ledger-test-adapter"
        version = setting("SDK_VERSION")
        artifact(file(setting("SDK_JAR")))
        pom {
            name = "Veridger test adapter"
            description = "Links JUnit tests to the test cases of Veridger and writes the manifest and the results as files, with zero network calls."
            url = "https://github.com/jaeseongs95/veridger"
            licenses {
                license {
                    name = "AGPL-3.0-or-later"
                    url = "https://www.gnu.org/licenses/agpl-3.0.html"
                }
            }
            scm {
                url = "https://github.com/jaeseongs95/veridger"
            }
        }
    }
    repositories.maven {
        name = "target"
        url = uri(setting("SDK_REPOSITORY"))
        credentials {
            username = setting("SDK_USER")
            password = setting("SDK_PASSWORD")
        }
    }
}
