import cloche.standard.*

plugins {
    id("cloche.standard")
    kotlin("jvm")
}

group = "settingdust.async_structure_placer"
base { archivesName = "async-structure-placer" }
java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))

val dependencyHandler = dependencies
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
                val notation = "maven.modrinth:c2me-fabric:0.4.0-alpha.0.30+1.21.1"
                val bundle = configurations.detachedConfiguration(dependencyHandler.create(notation))
                val modules = zipTree(provider { bundle.singleFile }).matching { include("META-INF/jars/*.jar") }
                // Only javac needs the scheduler signatures. Cloche would also scan the mod’s access widener.
                val schedulerApi = modules.matching { include("META-INF/jars/c2me-fabric-base-*.jar") }
                tasks.compileJava { classpath += files(provider { schedulerApi.singleFile }) }
                if (providers.gradleProperty("testC2me").isPresent) {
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
    require(listOf("route", "rangeTrial", "expiryTrial").none { providers.gradleProperty(it).isPresent }) {
        "Performance scenarios were removed. Use -PsmokeScenario=movement for the functional check."
    }
    val scenarios = setOf("mansionTrial", "localMansions", "demandTrial", "candidateSurvey",
        "remoteTrial", "mixedTrial", "recoveryTrial", "movement", "jigsawBaseline")
    val selected = scenarios.filter { providers.gradleProperty(it).isPresent } +
        listOfNotNull(providers.gradleProperty("smokeScenario").orNull)
    require(selected.size <= 1) { "Select one smoke scenario: $selected" }
    val scenario = selected.singleOrNull() ?: "default"
    require(scenario == "default" || scenario in scenarios) { "Unknown smoke scenario: $scenario" }
    if (scenario != "default") systemProperty("asp.$scenario", true)
    val mansion = scenario in setOf("mansionTrial", "localMansions", "demandTrial")
    if (mansion) {
        systemProperty("asp.mansionTrial", true)
        maxHeapSize = "8g"
    }
    systemProperty("asp.normalTerrain", mansion || scenario == "candidateSurvey" || scenario == "jigsawBaseline")
    if (scenario == "jigsawBaseline") {
        classpath = classpath.filter { !it.name.contains("structure-layout-optimizer") }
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
