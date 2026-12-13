plugins {
    id("com.github.spotbugs")
    id("jacoco")
}

group = "com.aureleconomy"
version = "1.5.5-26.2.x"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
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
    compileOnly("io.papermc.paper:paper-api:26.2.build.132-stable")

    implementation("com.zaxxer:HikariCP:5.1.0")
    implementation("com.mysql:mysql-connector-j:8.4.0")
    implementation("com.google.code.gson:gson:2.15.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.5")
    testImplementation("org.mockito:mockito-core:5.25.0")
    testImplementation("org.mockito:mockito-junit-jupiter:5.25.0")
    testImplementation("io.papermc.paper:paper-api:26.2.build.132-stable")
    testImplementation("net.kyori:adventure-api:4.17.0")
    testImplementation("com.github.MilkBowl:VaultAPI:1.7") {
        exclude(group = "org.bukkit", module = "bukkit")
    }
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.54.1.0")
    testRuntimeOnly("net.bytebuddy:byte-buddy-agent:1.18.17")
}

sourceSets {
    main {
        java {
            srcDirs("../../src/main/java", "src/main/java")
        }
        resources {
            srcDirs("../../src/main/resources")
        }
    }
    test {
        java {
            srcDirs("../../src/test/java", "src/test/java")
        }
        resources {
            srcDirs("../../src/test/resources")
        }
    }
}

spotbugs {
    effort.set(com.github.spotbugs.snom.Effort.MAX)
    reportLevel.set(com.github.spotbugs.snom.Confidence.HIGH)
}

tasks.spotbugsMain { enabled = false }
tasks.spotbugsTest { enabled = false }

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required = true
        html.required = true
    }
}

tasks.jacocoTestCoverageVerification {
    violationRules {
        rule {
            limit {
                minimum = "0.0".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = Charsets.UTF_8.name()
    options.release = 25
    options.compilerArgs.add("--enable-preview")
}

tasks.withType<ProcessResources>().configureEach {
    filteringCharset = Charsets.UTF_8.name()
}

tasks.test {
    useJUnitPlatform()

    // The test JVM needs writable scratch space for two things that fail
    // cryptically without it: SQLite's WAL maps a shared memory segment, and the
    // Byte Buddy agent unpacks itself at startup. When TEMP points at a full
    // system drive the suite reports dozens of unrelated failures
    // (SQLITE_IOERR_SHMSIZE, "Could not initialize plugin: MockMaker") rather
    // than anything about the code under test. Honour an explicit AURELIUM_TEST_TMP,
    // otherwise fall back to a directory beside the build output.
    val testTmp: File = System.getenv("AURELIUM_TEST_TMP")?.let { File(it) }
        ?: layout.buildDirectory.dir("test-tmp").get().asFile.also { it.mkdirs() }
    jvmArgs("-Djava.io.tmpdir=" + testTmp.absolutePath)

    jvmArgs(
        "--enable-preview",
        "-Dnet.bytebuddy.experimental=true",
        "--add-opens", "java.base/java.lang=ALL-UNNAMED",
        "--add-opens", "java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens", "java.base/jdk.internal.reflect=ALL-UNNAMED",
        "--add-opens", "java.base/java.util=ALL-UNNAMED"
    )
    doFirst {
        val agent = configurations.testRuntimeClasspath.get().find { it.name.contains("byte-buddy-agent") }
        if (agent != null) {
            jvmArgs("-javaagent:${agent.absolutePath}")
        }
    }
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName = "Aurelium-1.5.5-26.2.x"
    archiveVersion = ""
    archiveClassifier = ""

    manifest {
        attributes("Main-Class" to "com.aureleconomy.AurelEconomy")
        attributes("Implementation-Version" to "1.5.5-26.2.x")
    }
}
