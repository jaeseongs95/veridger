// The request body limit of the two servers in one place: a servlet filter that refuses a body over the limit (also one that is sent
// in chunks and declares no length) and hands a body within it on from memory, with the parameters of a form body. ledger-mcp-server
// and ledger-admin-web use it; it is a module of its own because ledger-application may name no servlet or Spring Web type (its
// ArchitectureTest).
plugins {
    id("veridger.java-module")
    id("veridger.mutation-tests")
}

dependencies {
    // OncePerRequestFilter, HandlerExceptionResolver, MediaType and ErrorResponseException (Spring Framework, Boot BOM); the
    // filter extends one of them and takes another in its constructor, so they are part of the API of this module.
    api("org.springframework:spring-webmvc")
    // The web server factory and its customizer contract: the supertype of LoopbackListener, so part of the API.
    api("org.springframework.boot:spring-boot-web-server")
    // The servlet API (jakarta.servlet): the embedded Tomcat of each server ships it at run time, so the module only compiles
    // against it (the patched version of the build, see libs.versions.toml). Without tomcat-annotations-api, as the Tomcat
    // starter of Spring Boot takes it: the servers never have it, and the filter needs no annotation of it.
    compileOnly("org.apache.tomcat.embed:tomcat-embed-core") {
        exclude(group = "org.apache.tomcat", module = "tomcat-annotations-api")
    }

    // The small tests (src/test: the filter on mock requests, without a container or a Spring context) use the servlet API and the
    // mock requests of spring-test (versions of the Boot BOM).
    testImplementation("org.apache.tomcat.embed:tomcat-embed-core") {
        exclude(group = "org.apache.tomcat", module = "tomcat-annotations-api")
    }
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // The kind and the numbers of the test cases (@VeridgerKind, @VeridgerCase).
    testImplementation(project(":ledger-test-adapter"))
}
