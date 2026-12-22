// Root build: declares plugin versions once. Shared service configuration lives in backend/build.gradle.kts.
plugins {
    id("org.springframework.boot") version "4.1.0" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
}

allprojects {
    group = "com.nexabank"
    version = "0.2.0-SNAPSHOT"
}
