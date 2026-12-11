plugins {
    `java-library`
}

description = "LengPer 26.2 Self-Developed Exclusive Client Core (Pre-Main Agent + Multi-Core Engine + Join-Time CAS Asset Streaming)"

dependencies {
    api(project(":lengper-mio-api"))
    implementation("org.ow2.asm:asm:9.10.1")
    implementation("org.ow2.asm:asm-commons:9.10.1")
    implementation("org.ow2.asm:asm-tree:9.10.1")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("org.slf4j:slf4j-api:2.0.18")

    testImplementation(project(":lengper-mio-runtime"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.0")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.18")
}

val clientAgentManifest = mapOf(
    "Premain-Class" to "org.lengper.client.agent.LengPerClientAgent",
    "Agent-Class" to "org.lengper.client.agent.LengPerClientAgent",
    "Can-Redefine-Classes" to "true",
    "Can-Retransform-Classes" to "true",
    "Implementation-Title" to "LengPer-Client",
    "Implementation-Version" to project.version
)

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    archiveBaseName.set("lengper-client")
    manifest {
        attributes(clientAgentManifest)
    }
}

/**
 * 构建开箱即用的自包含客户端 Agent JAR：
 * 玩家启动原版 Minecraft 26.2 时只需添加 JVM 参数：-javaagent:lengper-client-all.jar
 */
tasks.register<Jar>("fatClientAgentJar") {
    group = "build"
    description = "Builds a self-contained standalone LengPer 26.2 Client Pre-Main Agent JAR"
    archiveBaseName.set("lengper-client")
    archiveClassifier.set("all")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(clientAgentManifest)
    }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF", "module-info.class")
    }
}
