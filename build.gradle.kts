plugins { `java-library`; `maven-publish`; signing }

group = "com.bivrotha"
version = "0.5.0"

repositories { mavenCentral() }

// Zero runtime dependencies: only the JDK (java.net.http) is used.
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

java { withSourcesJar(); withJavadocJar() }
tasks.withType<JavaCompile> { options.release.set(11) }
tasks.test { useJUnitPlatform() }

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "bivrotha"
            from(components["java"])
            pom {
                name.set("Bivrotha Java SDK")
                description.set("Server-side, consent-gated Bivrotha client for Java 11+, zero dependencies.")
                url.set("https://github.com/bivrotha-dev/bivrotha-java")
                licenses { license { name.set("Apache-2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0") } }
                developers { developer { id.set("bivrotha"); name.set("Bivrotha"); email.set("sdk@bivrotha.com") } }
                scm { url.set("https://github.com/bivrotha-dev/bivrotha-java"); connection.set("scm:git:https://github.com/bivrotha-dev/bivrotha-java.git") }
            }
        }
    }
    // CI zips this directory and uploads it to the Central Portal (tools/sdk-ci/java.yml).
    repositories { maven { name = "staging"; url = uri(layout.buildDirectory.dir("staging")) } }
}

signing {
    val key = System.getenv("SIGNING_KEY")
    if (key != null) {
        useInMemoryPgpKeys(key, System.getenv("SIGNING_PASSWORD"))
        sign(publishing.publications["maven"])
    }
}
