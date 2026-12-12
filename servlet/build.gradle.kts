plugins {
    `java-library`
}

description = "A javax.servlet servlet that serves the JVM thread dump from jvm-threaddump-generator."

dependencies {
    api(project(":jvm-threaddump-generator"))
    compileOnly(libs.servlet.api)
    testImplementation(libs.servlet.api)
}
