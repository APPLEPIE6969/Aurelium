plugins {
    id("java")
}

group = "mock"
version = "1.0"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    // The PaperMC repository first: the paper-api artifact only lives there,
    // and asking Maven Central for it first means a hiccup on Central's CDN
    // fails the build instead of moving on to the repository that has it.
    maven("https://repo.papermc.io/repository/maven-public/")
    mavenCentral()
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.1.2.build.65-stable")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = Charsets.UTF_8.name()
    options.release = 25
}
