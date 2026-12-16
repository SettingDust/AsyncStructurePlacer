plugins {
    java
    kotlin("jvm") version "2.2.0"
    id("com.palantir.git-version") version "4.2.0"
    id("earth.terrarium.cloche") version "0.17.7-dust.0"
}

group = "settingdust.async_structure_placer"
val gitVersion: groovy.lang.Closure<String> by extra
version = gitVersion()
base { archivesName = "async-structure-placer" }
java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))

repositories {
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeModule("maven.modrinth", "c2me-fabric") }
    }
    mavenCentral()
    cloche {
        librariesMinecraft()
        main()
        mavenFabric()
    }
}

cloche {
    metadata {
        modId = "async_structure_placer"
        name = "AsyncStructurePlacer"
        license = "Apache-2.0"
        author("SettingDust")
        sources = project.property("source").toString()
    }
    mappings { official() }
    fabric("fabric:1.21") {
        minecraftVersion = "1.21.1"
        loaderVersion = "0.18.4"
        mixins.from("src/fabric/1.21/main/async_structure_placer.mixins.json")
        runs {
            server()
            client()
        }
        dependencies {
            modImplementation("net.fabricmc:fabric-language-kotlin:1.13.7+kotlin.2.2.21")
            if (providers.gradleProperty("testC2me").isPresent) {
                val notation = "maven.modrinth:c2me-fabric:0.4.0-alpha.0.30+1.21.1"
                val bundle = configurations.detachedConfiguration(project.dependencies.create(notation))
                val modules = zipTree(bundle.singleFile).matching { include("META-INF/jars/*.jar") }
                modRuntimeOnly(notation)
                modRuntimeOnly(files(modules.files))
            }
        }
        metadata {
            dependency {
                modId = "minecraft"
                version { start = "1.21.1"; end = "1.21.2" }
            }
            dependency { modId = "fabric-language-kotlin" }
        }
    }
}

val fabricMain = sourceSets["fabric121"]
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
    doFirst { workingDir.mkdirs() }
    systemProperty("fabric.development", true)
    systemProperty("java.awt.headless", true)
    systemProperty("fabric.classPathGroups", listOf(fabricMain, smoke).joinToString(File.pathSeparator.repeat(2)) {
        it.output.files.filter { f -> f.exists() }.joinToString(File.pathSeparator) { f -> f.absolutePath }
    })
    args("--help")
}
