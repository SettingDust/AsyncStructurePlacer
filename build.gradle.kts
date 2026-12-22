import cloche.standard.*

plugins {
    id("cloche.standard")
    kotlin("jvm")
}

group = "settingdust.async_structure_placer"
base { archivesName = "async-structure-placer" }
java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))

val mixinConfig = layout.projectDirectory.file("src/main/resources/async_structure_placer.mixins.json")

cloche {
    metadata {
        modId = "async_structure_placer"
        name = "AsyncStructurePlacer"
        license = "Apache-2.0"
        author("SettingDust")
        sources = project.property("source").toString()
    }
    singleTarget {
        fabric {
            minecraftVersion.set("1.21.1")
            loaderVersion.set("0.20.1")
            minecraftDefaults(project)
            includedClient()
            mappings { official() }
            mixins.from(mixinConfig)
            runs {
                server()
                client()
            }
            dependencies {
                modImplementation("net.fabricmc:fabric-language-kotlin:1.13.11+kotlin.2.3.21")
                modRuntimeOnly("net.fabricmc.fabric-api:fabric-api:0.116.19+1.21.1")
                modRuntimeOnly("maven.modrinth:structure-layout-optimizer:1.0.13+1.21.1-fabric")
                // Resourceful Config shares the version number across loaders.
                modRuntimeOnly("maven.modrinth:resourceful-config:dQh99ERC")
                if (providers.gradleProperty("testC2me").isPresent) {
                    val notation = "maven.modrinth:c2me-fabric:0.4.0-alpha.0.30+1.21.1"
                    val bundle = configurations.detachedConfiguration(project.dependencies.create(notation))
                    val modules = zipTree(bundle.singleFile).matching { include("META-INF/jars/*.jar") }
                    modRuntimeOnly(notation)
                    modRuntimeOnly(files(modules.files))
                }
            }
            metadata {
                dependency { modId = "fabric-language-kotlin" }
            }
        }
    }
}

// Cloche already supplies the processed copy and registers it in Fabric metadata.
tasks.processResources {
    val original = mixinConfig.asFile
    exclude { it.file == original }
}

val fabricMain = sourceSets["main"]
val smoke by sourceSets.creating {
    compileClasspath += fabricMain.output + fabricMain.compileClasspath
    runtimeClasspath += fabricMain.output + fabricMain.runtimeClasspath
}

val smokeQueueAgent by tasks.registering(Jar::class) {
    from(smoke.output) { include("test/QueueAgent*.class") }
    archiveClassifier.set("smoke-queue-agent")
    destinationDirectory.set(layout.buildDirectory.dir("smoke-agent"))
    manifest.attributes["Premain-Class"] = "test.QueueAgent"
}

tasks.register<JavaExec>("worldgenSmoke") {
    dependsOn(smoke.classesTaskName)
    classpath = smoke.runtimeClasspath
    mainClass.set("net.fabricmc.loader.impl.launch.knot.KnotServer")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(if (providers.gradleProperty("testC2me").isPresent) 25 else 21))
    })
    workingDir = layout.buildDirectory.dir("smoke-world").get().asFile
    systemProperty("fabric.development", true)
    systemProperty("java.awt.headless", true)
    if (listOf("mansionTrial", "localMansions", "demandTrial").any { providers.gradleProperty(it).isPresent }) {
        systemProperty("asp.demandTrial", providers.gradleProperty("demandTrial").isPresent)
        require(listOf("route", "expiryTrial", "recoveryTrial", "candidateSurvey").none { providers.gradleProperty(it).isPresent })
        systemProperty("asp.mansionTrial", true)
        systemProperty("asp.localMansions", providers.gradleProperty("localMansions").isPresent)
        systemProperty("asp.noiseRoute", true)
        maxHeapSize = "8g"
    }
    if (providers.gradleProperty("candidateSurvey").isPresent) {
        require(listOf("route", "expiryTrial", "recoveryTrial").none { providers.gradleProperty(it).isPresent })
        systemProperty("asp.candidateSurvey", true)
        systemProperty("asp.noiseRoute", true)
    }
    if (providers.gradleProperty("rangeTrial").isPresent) {
        require(listOf("route", "expiryTrial", "recoveryTrial", "candidateSurvey", "mansionTrial",
            "localMansions", "demandTrial", "remoteTrial", "mixedTrial", "normalTerrain").none { providers.gradleProperty(it).isPresent })
        systemProperty("asp.rangeTrial", true)
        systemProperty("asp.rangeReverse", providers.gradleProperty("rangeReverse").isPresent)
        systemProperty("asp.noiseRoute", true)
        maxHeapSize = "8g"
    }
    if (providers.gradleProperty("mixedTrial").isPresent) {
        require(listOf("route", "expiryTrial", "recoveryTrial", "candidateSurvey", "mansionTrial",
            "localMansions", "demandTrial", "remoteTrial", "normalTerrain").none { providers.gradleProperty(it).isPresent })
        systemProperty("asp.mixedTrial", true)
    }
    if (providers.gradleProperty("recoveryTrial").isPresent) {
        require(!providers.gradleProperty("route").isPresent && !providers.gradleProperty("expiryTrial").isPresent)
        systemProperty("asp.recoveryTrial", true)
    }
    if (providers.gradleProperty("remoteTrial").isPresent) {
        require(listOf("route", "expiryTrial", "recoveryTrial", "candidateSurvey", "mansionTrial",
            "localMansions", "demandTrial", "normalTerrain").none { providers.gradleProperty(it).isPresent })
        systemProperty("asp.remoteTrial", true)
    }
    providers.gradleProperty("route").orNull?.let {
        require(it in setOf("on", "off", "long", "turn", "return"))
        systemProperty("asp.route", it)
        systemProperty("asp.routeOff", providers.gradleProperty("routeOff").isPresent)
        systemProperty("asp.predictOnJoin", providers.gradleProperty("predictOnJoin").isPresent)
        require(!providers.gradleProperty("joinNear").isPresent && !providers.gradleProperty("joinBudget").isPresent) {
            "The joinNear and joinBudget experiments have been removed."
        }
        systemProperty("asp.routeStart", providers.gradleProperty("routeStart").orElse("4096").get())
        systemProperty("asp.routeStartZ", providers.gradleProperty("routeStartZ").orElse("2").get())
        val fixedLead = providers.gradleProperty("routeLead").orNull?.toInt()
        val travelTicks = providers.gradleProperty("routeTicks").orNull?.toInt()
        val rangeTrial = providers.gradleProperty("routeRange").isPresent
        require(rangeTrial || (fixedLead == null && travelTicks == null))
        if (rangeTrial) {
            if (fixedLead != null) {
                require(fixedLead == 64 || fixedLead == 128)
                systemProperty("asp.routeLead", fixedLead)
            }
            if (travelTicks != null) {
                require(travelTicks >= 96 && travelTicks % 2 == 0)
                systemProperty("asp.routeTicks", travelTicks)
            }
            require(providers.gradleProperty("normalTerrain").isPresent && it in listOf("on", "return", "turn"))
            systemProperty("asp.routeRange", true)
        }
        systemProperty("asp.holdTicks", providers.gradleProperty("holdTicks").orElse("0").get())
        systemProperty("asp.routeStages", providers.gradleProperty("routeStages").isPresent)
        if (providers.gradleProperty("routeCost").isPresent) {
            systemProperty("asp.routeCost", true)
            jvmArgs("-XX:FlightRecorderOptions=stackdepth=256")
        }
        val entityTrace = providers.gradleProperty("entityTrace").orNull
        val routeTrace = providers.gradleProperty("routeTrace").orNull
        require(entityTrace == null || routeTrace == null) { "Choose entityTrace or routeTrace" }
        (entityTrace ?: routeTrace)?.let { trace ->
            require(trace.matches(Regex("[a-zA-Z0-9_-]+")))
            val key = if (entityTrace != null) "asp.entityTrace" else "asp.routeTrace"
            systemProperty(key, layout.buildDirectory.file("$trace.jfr").get().asFile.absolutePath)
        }
        val routeWorlds = providers.gradleProperty("routeWorlds").orNull?.toInt()
        val entityWorlds = providers.gradleProperty("entityWorlds").orNull?.toInt()
        require(routeWorlds == null || entityWorlds == null || routeWorlds == entityWorlds) {
            "Conflicting routeWorlds and entityWorlds"
        }
        // Legacy entity recordings defaulted to one world even on noise terrain.
        val worlds = if (rangeTrial && fixedLead != null) {
            require(entityTrace == null && entityWorlds == null)
            routeWorlds ?: 2
        } else if (rangeTrial) {
            require((routeWorlds == null || routeWorlds == 5) && entityTrace == null && entityWorlds == null)
            5
        } else routeWorlds ?: entityWorlds ?: if (entityTrace != null) 1 else null
        if (worlds != null) {
            require(worlds > 0)
            systemProperty("asp.routeWorlds", worlds)
        }
        if (providers.gradleProperty("testC2me").isPresent && providers.gradleProperty("routeStages").isPresent) {
            dependsOn(smokeQueueAgent)
            jvmArgs("-javaagent:${smokeQueueAgent.get().archiveFile.get().asFile.absolutePath}")
        }
        systemProperty("asp.keepPredictions", providers.gradleProperty("keepPredictions").isPresent)
        systemProperty("asp.pauseTicks", providers.gradleProperty("pauseTicks").orElse("0").get())
        maxHeapSize = "6g"
        if (providers.gradleProperty("normalTerrain").isPresent) {
            systemProperty("asp.noiseRoute", true)
            if (!rangeTrial) {
                val distance = providers.gradleProperty("villageDistance").orElse("512").get().toInt()
                require(distance == 256 || distance == 512)
                systemProperty("asp.villageDistance", distance)
                val depth = providers.gradleProperty("villageDepth").orElse("48").get().toInt()
                require(depth in 0..64)
                systemProperty("asp.villageDepth", depth)
            }
            maxHeapSize = "10g"
        }
    }
    providers.gradleProperty("expiryTrial").orNull?.let {
        require(it == "normal" || it == "reverse")
        systemProperty("asp.expiryTrial", it)
        maxHeapSize = "10g"
    }
    doFirst {
        workingDir.mkdirs()
        // Fabric scans java.class.path directly and cannot see Gradle’s manifest-only classpath JAR.
        if (File.separatorChar == '\\') {
            val argsFile = temporaryDir.resolve("classpath.args")
            argsFile.writeText("-cp \"${classpath.asPath.replace(File.separatorChar, '/')}\"")
            classpath = files()
            jvmArgs("@${argsFile.absolutePath}")
        }
        systemProperty("fabric.classPathGroups", listOf(fabricMain, smoke).joinToString(File.pathSeparator.repeat(2)) {
            it.output.files.filter { f -> f.exists() }.joinToString(File.pathSeparator) { f -> f.absolutePath }
        })
    }
    args("--help")
}
