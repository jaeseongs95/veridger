// The command line machinery (the runner, the refusals, the usage text, the exit codes) and the helpers that the commands of the client
// and of the server share. It holds no command, and nothing of the ledger database, so both sides may depend on it.
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
    `java-test-fixtures`
}

dependencies {
    // the runner, the messages and the logging of a program built on this module
    api("org.springframework.boot:spring-boot-starter")
    // the command and its registry; the excluded two serve the annotated commands, which the product does not have
    api(libs.spring.shell.core) {
        exclude(group = "org.glassfish", module = "jakarta.el")
        exclude(group = "org.hibernate.validator", module = "hibernate-validator")
    }
    // the deprecations of the product and the case numbers in the files of tests-migrate
    api(project(":ledger-domain"))
    // the files and folders that the options name, and the account of the process
    api(project(":ledger-files"))
    // the size of a file of tests
    implementation(project(":ledger-test-format"))
    // the form of the number of a test case (ManifestFormat)
    implementation(project(":ledger-test-adapter"))
    // the defaults of an installation, which name the instance
    implementation(project(":ledger-seed"))
    // the files that the steps of tests-migrate hand to each other
    implementation("tools.jackson.core:jackson-databind")

    // The recording output, the locale and the conditions on the file system that the tests of the commands share.
    testFixturesApi(project(":ledger-test-platform"))
    testFixturesApi(testFixtures(project(":ledger-files")))
    testFixturesApi(platform(libs.spring.boot.bom))
    testFixturesApi("org.springframework.boot:spring-boot-starter-test")

    for (suite in listOf("testImplementation", "repositoryScanTestImplementation")) {
        suite(project(":ledger-test-platform"))
        suite("org.springframework.boot:spring-boot-starter-test")
    }
    repositoryScanTestImplementation(libs.archunit)
}
