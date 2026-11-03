plugins {
    java
    id("org.springframework.boot") version "4.0.9"
}

group = "com.example"
version = "0.1.0"
description = "Distributed sliding-window rate limiter for Spring Cloud Gateway"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

// Pinned to the exact pairing Spring Cloud 2025.1.4 declares (spring-boot.version=4.0.9).
// Bumping one without the other is the usual source of mystery NoSuchMethodError at runtime.
val springBootVersion = "4.0.9"
val springCloudVersion = "2025.1.4"

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    implementation(platform("org.springframework.cloud:spring-cloud-dependencies:$springCloudVersion"))

    implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webflux")
    implementation("org.springframework.boot:spring-boot-starter-data-redis-reactive")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.projectreactor:reactor-test")
    testImplementation("org.testcontainers:testcontainers")
    // Testcontainers 2.x renamed the JUnit 5 module from `junit-jupiter` to
    // `testcontainers-junit-jupiter`.
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
}

tasks.withType<JavaCompile>().configureEach {
    // The Spring Boot plugin already adds -parameters, which Spring MVC and
    // constructor binding rely on for argument-name reflection.
    options.compilerArgs.add("-Xlint:all")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
