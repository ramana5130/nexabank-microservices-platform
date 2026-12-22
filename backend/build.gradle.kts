// Configuration shared by every backend service.
subprojects {
    apply(plugin = "java")
    apply(plugin = "org.springframework.boot")
    apply(plugin = "io.spring.dependency-management")

    repositories {
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    dependencies {
        add("implementation", "org.springframework.boot:spring-boot-starter-webmvc")
        add("implementation", "org.springframework.boot:spring-boot-starter-validation")
        add("implementation", "org.springframework.boot:spring-boot-starter-actuator")
        if (project.name != "api-gateway") {
            add("implementation", "org.springframework.boot:spring-boot-starter-data-jpa")
            add("implementation", "org.springframework.boot:spring-boot-starter-flyway")
            add("implementation", "org.flywaydb:flyway-sqlserver")
            add("runtimeOnly", "com.microsoft.sqlserver:mssql-jdbc")
        }

        add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
        add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}
