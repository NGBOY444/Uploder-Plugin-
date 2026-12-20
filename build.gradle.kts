plugins {
    java
    id("com.gradleup.shadow") version "8.3.5"
}

group = "com.example.uploader"
version = "1.0.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    implementation("io.javalin:javalin:6.4.0")
    implementation("org.slf4j:slf4j-simple:2.0.16")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
}

tasks {
    shadowJar {
        archiveClassifier.set("")
        // Relocate Javalin/Jetty/Jackson to avoid conflicts with other plugins
        relocate("io.javalin", "com.example.uploader.libs.javalin")
        relocate("org.eclipse.jetty", "com.example.uploader.libs.jetty")
        relocate("com.fasterxml.jackson", "com.example.uploader.libs.jackson")
    }
    build {
        dependsOn(shadowJar)
    }
}
