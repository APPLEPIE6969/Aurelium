plugins {
    id("java")
}

group = "com.aureleconomy"
  version = "1.5.5"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

repositories {
    // The PaperMC repository first: it proxies Maven Central, so the
    // artifacts are found there without asking Central for them, and a
    // rate limit on Central cannot fail the build.
    maven("https://repo.papermc.io/repository/maven-public/")
    mavenCentral()
    maven("https://jitpack.io")
}

dependencies {
    // Common API-only dependencies
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") {
        exclude(group = "org.bukkit", module = "bukkit")
    }
}

tasks.jar {
    enabled = false
}
