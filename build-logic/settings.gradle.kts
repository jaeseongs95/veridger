// The convention plugins of the build (org.veridger.gradle): what every module of the repository shares, applied by plugin id in
// each module script instead of being pushed into the modules from the root script. Written in Java with java-gradle-plugin,
// which needs nothing but the Gradle API at run time; its tests use the JUnit and AssertJ of the modules' tests, so the build logic
// adds no artifact to the dependency verification.
rootProject.name = "build-logic"

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
