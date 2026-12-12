import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.maven.publish) apply false
}

// Inside subprojects {}, the libs accessor would look up the subproject's catalog extension.
val catalog = libs

subprojects {
    apply(plugin = "java-library")
    // Adds the sources and Javadoc JARs and the publishToMavenCentral task.
    apply(plugin = "com.vanniktech.maven.publish")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(17)
        }
    }

    // Compile on 17 for Java 8, so the JARs load on Java 8 and testOnJava8 can run the tests there.
    tasks.withType<JavaCompile>().configureEach {
        options.release = 8
    }

    // Document the Java 8 API, and keep doclint's other checks without demanding a
    // comment on every member.
    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).apply {
            addStringOption("-release", "8")
            addBooleanOption("Xdoclint:all,-missing", true)
        }
    }

    // Release 2.x was published as widen:ARTIFACT. Declaring that capability makes Gradle
    // report a conflict when a build has both groups, instead of loading both copies of
    // com.widen.util.td. A declared capability replaces the implicit one, so declare both.
    listOf("apiElements", "runtimeElements").forEach { name ->
        configurations.named(name) {
            outgoing.capability("${project.group}:${project.name}:${project.version}")
            outgoing.capability("widen:${project.name}:${project.version}")
        }
    }

    repositories {
        mavenCentral()
    }

    dependencies {
        "testImplementation"(platform(catalog.junit.bom))
        "testImplementation"(catalog.junit.jupiter)
        "testImplementation"(catalog.assertj.core)
        "testImplementation"(catalog.mockito.core)
        "testRuntimeOnly"(catalog.junit.launcher)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // Tests assert formatted output, so pin the locale that formats it.
        systemProperty("user.language", "en")
        systemProperty("user.country", "US")
    }

    val testSourceSet = the<SourceSetContainer>()["test"]
    val java8Launcher = the<JavaToolchainService>().launcherFor {
        languageVersion = JavaLanguageVersion.of(8)
    }
    val testOnJava8 = tasks.register<Test>("testOnJava8") {
        description = "Runs the tests on a Java 8 JVM."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = testSourceSet.output.classesDirs
        classpath = testSourceSet.runtimeClasspath
        javaLauncher = java8Launcher
    }
    tasks.named("check") {
        dependsOn(testOnJava8)
    }

    configure<MavenPublishBaseExtension> {
        // Uploads a deployment that a maintainer publishes on the Central Portal.
        publishToMavenCentral()
        // Signing is required for release versions and skipped for snapshots without a key.
        signAllPublications()

        pom {
            name = project.name
            description = provider { project.description }
            url = "https://github.com/Widen/jvm-threaddump"
            licenses {
                license {
                    name = "The Apache License, Version 2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    distribution = "repo"
                }
            }
            developers {
                developer {
                    id = "uriahcarpenter"
                    name = "Uriah Carpenter"
                    url = "https://github.com/uriahcarpenter"
                }
            }
            scm {
                url = "https://github.com/Widen/jvm-threaddump"
                connection = "scm:git:https://github.com/Widen/jvm-threaddump.git"
                developerConnection = "scm:git:ssh://git@github.com/Widen/jvm-threaddump.git"
            }
        }
    }
}
