plugins { `java-library`; `maven-publish` }

group = "com.bivrotha"
version = "0.1.0"

repositories { mavenCentral() }

// Zero runtime dependencies: only the JDK (java.net.http) is used.
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

tasks.withType<JavaCompile> { options.release.set(11) }
tasks.test { useJUnitPlatform() }

publishing {
    publications { create<MavenPublication>("maven") { artifactId = "bivrotha"; from(components["java"]) } }
}
