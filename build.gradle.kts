plugins {
    id("java")
    id("application")
}

group = "org.example"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

val lwjglVersion = "3.4.1"

dependencies {
    implementation(platform("org.lwjgl:lwjgl-bom:$lwjglVersion"))

    implementation("org.lwjgl:lwjgl")
    implementation("org.lwjgl:lwjgl-glfw")
    implementation("org.lwjgl:lwjgl-assimp")
    implementation("org.lwjgl:lwjgl-openal")
    implementation("org.lwjgl:lwjgl-shaderc")
    implementation("org.lwjgl:lwjgl-stb")
    implementation("org.lwjgl:lwjgl-vulkan")

    implementation("org.joml:joml:1.10.8")
    implementation("javazoom:jlayer:1.0.1")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    runtimeOnly("org.lwjgl:lwjgl:$lwjglVersion:natives-windows")
    runtimeOnly("org.lwjgl:lwjgl-glfw:$lwjglVersion:natives-windows")
    runtimeOnly("org.lwjgl:lwjgl-assimp:$lwjglVersion:natives-windows")
    runtimeOnly("org.lwjgl:lwjgl-openal:$lwjglVersion:natives-windows")
    runtimeOnly("org.lwjgl:lwjgl-shaderc:$lwjglVersion:natives-windows")
    runtimeOnly("org.lwjgl:lwjgl-stb:$lwjglVersion:natives-windows")
}

application {
    mainClass.set("core.Main")
}

// M1c's visible sample lives outside src/main/java on purpose: it is a sample, not
// part of the library API. Compile/run it with `./gradlew runM1Sample`.
val m1Sample = sourceSets.create("m1Sample") {
    java.setSrcDirs(listOf("samples/M1_Basics"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

tasks.register<JavaExec>("runM1Sample") {
    group = "sample"
    description = "Runs the M1c GPU resource sample with a visible Vulkan window."
    classpath = m1Sample.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

val m2Sample = sourceSets.create("m2Sample") {
    java.setSrcDirs(listOf("samples/M2_Basics"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

tasks.register<JavaExec>("runM2Sample") {
    group = "sample"
    description = "Runs the M2 Canvas, sprite, text, RenderTexture and UI sample."
    classpath = m2Sample.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

val m3Floor = sourceSets.create("m3Floor") {
    java.setSrcDirs(listOf("samples/M3_Floor"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3Shapes = sourceSets.create("m3Shapes") {
    java.setSrcDirs(listOf("samples/M3_Shapes"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3Stress = sourceSets.create("m3Stress") {
    java.setSrcDirs(listOf("samples/M3_Stress"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3bEditor = sourceSets.create("m3bEditor") {
    java.setSrcDirs(listOf("samples/M3b_Editor"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3bGenerated = sourceSets.create("m3bGenerated") {
    java.setSrcDirs(listOf("samples/M3b_Generated"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3bStructureEditor = sourceSets.create("m3bStructureEditor") {
    java.setSrcDirs(listOf("samples/M3b_StructureEditor"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3bStructureUse = sourceSets.create("m3bStructureUse") {
    java.setSrcDirs(listOf("samples/M3b_StructureUse"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3xDraw3DGallery = sourceSets.create("m3xDraw3DGallery") {
    java.setSrcDirs(listOf("samples/M3x_Draw3DGallery"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3xDebugTools = sourceSets.create("m3xDebugTools") {
    java.setSrcDirs(listOf("samples/M3x_DebugTools"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3cLighting = sourceSets.create("m3cLighting") {
    java.setSrcDirs(listOf("samples/M3c_Lighting"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3cNav = sourceSets.create("m3cNav") {
    java.setSrcDirs(listOf("samples/M3c_Nav"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m3cPhysics = sourceSets.create("m3cPhysics") {
    java.setSrcDirs(listOf("samples/M3c_Physics"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val scratchScene = sourceSets.create("scratchScene") {
    java.setSrcDirs(listOf("samples/Scratch_Scene"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m4SceneDemo = sourceSets.create("m4SceneDemo") {
    java.setSrcDirs(listOf("samples/M4_SceneDemo"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m4Entities = sourceSets.create("m4Entities") {
    java.setSrcDirs(listOf("samples/M4_Entities"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m4CameraWorld = sourceSets.create("m4CameraWorld") {
    java.setSrcDirs(listOf("samples/M4_CameraWorld"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m4Environment = sourceSets.create("m4Environment") {
    java.setSrcDirs(listOf("samples/M4_Environment"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m4Particles = sourceSets.create("m4Particles") {
    java.setSrcDirs(listOf("samples/M4_Particles"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m5ShaderGallery = sourceSets.create("m5ShaderGallery") {
    java.setSrcDirs(listOf("samples/M5_ShaderGallery"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m5PostAndSprites = sourceSets.create("m5PostAndSprites") {
    java.setSrcDirs(listOf("samples/M5_PostAndSprites"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m5ShaderLab = sourceSets.create("m5ShaderLab") {
    java.setSrcDirs(listOf("samples/M5_ShaderLab"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

// M6 game-side content lives only in samples; samples/common is shared by all three.
val m6SoundLab = sourceSets.create("m6SoundLab") {
    java.setSrcDirs(listOf("samples/common", "samples/M6_SoundLab"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m6SpatialWorld = sourceSets.create("m6SpatialWorld") {
    java.setSrcDirs(listOf("samples/common", "samples/M6_SpatialWorld"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

val m6Music = sourceSets.create("m6Music") {
    java.setSrcDirs(listOf("samples/common", "samples/M6_Music"))
    compileClasspath += sourceSets.main.get().output + configurations.getByName("runtimeClasspath")
    runtimeClasspath += output + compileClasspath
}

tasks.register<JavaExec>("runM3Floor") {
    group = "sample"
    description = "Runs the M3a floor sample with the Step 0.5 mouse-world visual proof."
    classpath = m3Floor.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3Shapes") {
    group = "sample"
    description = "Runs the M3a block-shape sample."
    classpath = m3Shapes.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3Stress") {
    group = "sample"
    description = "Runs the M3a voxel stress sample with continuous place/remove churn."
    classpath = m3Stress.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3bEditor") {
    group = "sample"
    description = "Runs the M3b editor sample: editing tools, undo/redo and .struct round-trip."
    classpath = m3bEditor.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3bGenerated") {
    group = "sample"
    description = "Runs the M3b generated sample: streamed biomes, caves, ores, water and labyrinth."
    classpath = m3bGenerated.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3bStructureEditor") {
    group = "sample"
    description = "Runs the M3b in-engine structure wireframe editor sample."
    classpath = m3bStructureEditor.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3bStructureUse") {
    group = "sample"
    description = "Loads a saved structure source and stamps it into a blank M3b scene."
    classpath = m3bStructureUse.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3xDraw3DGallery") {
    group = "sample"
    description = "Runs the M3x Draw3D gallery: lines, polygons, solids, text and markers."
    classpath = m3xDraw3DGallery.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3xDebugTools") {
    group = "sample"
    description = "Runs the M3x Debug sample: timed ring, categories, graph rings and world helpers."
    classpath = m3xDebugTools.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3cLighting") {
    group = "sample"
    description = "Runs the M3c lighting sample: propagated sky/block light, AO and runtime mode switches."
    classpath = m3cLighting.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3cNav") {
    group = "sample"
    description = "Runs the M3c navigation sample: A* paths, smoothing, followers and flow fields."
    classpath = m3cNav.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM3cPhysics") {
    group = "sample"
    description = "Runs the M3c physics sample: rigid bodies, joints, triggers, carry and controller."
    classpath = m3cPhysics.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runScratchScene") {
    group = "sample"
    description = "Runs scratch_scene: a blank scene with code-authored content and J/K/L camera modes."
    classpath = scratchScene.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM4SceneDemo") {
    group = "sample"
    description = "Runs the M4 scene sample: hierarchy, queries, picking and JSON save/load."
    classpath = m4SceneDemo.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM4Entities") {
    group = "sample"
    description = "Runs the M4 entities sample: components, hierarchy, lifetime and prefabs."
    classpath = m4Entities.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM4CameraWorld") {
    group = "sample"
    description = "Runs the M4 camera/world sample: controllers, world helpers and screen math."
    classpath = m4CameraWorld.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM4Environment") {
    group = "sample"
    description = "Runs the M4 environment sample: sky, fog, weather, water and post FX."
    classpath = m4Environment.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM4Particles") {
    group = "sample"
    description = "Runs the M4 particles sample: presets, bursts, decals, trails, beams and lightning."
    classpath = m4Particles.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM5ShaderGallery") {
    group = "sample"
    description = "Runs the M5 shader gallery: presets, a custom graph and hot reload."
    classpath = m5ShaderGallery.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM5PostAndSprites") {
    group = "sample"
    description = "Runs the M5 post-processing and sprite shader sample."
    classpath = m5PostAndSprites.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM5ShaderLab") {
    group = "sample"
    description = "Runs the interactive M5 node-graph shader lab."
    classpath = m5ShaderLab.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM6SoundLab") {
    group = "sample"
    description = "Runs the M6 procedural sound lab."
    classpath = m6SoundLab.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM6SpatialWorld") {
    group = "sample"
    description = "Runs the M6 3D audio and world-hook sample."
    classpath = m6SpatialWorld.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("runM6Music") {
    group = "sample"
    description = "Runs the M6 procedural music sample."
    classpath = m6Music.runtimeClasspath
    mainClass.set("Main")
    workingDir = rootProject.projectDir
}

tasks.withType<JavaExec>().configureEach {
    // Allow scenario flags to be forwarded from the Gradle command line, e.g.
    // ./gradlew runM3Floor --system-prop=onestep.sample.autoquit=true --system-prop=onestep.sample.forceF11=true
    System.getProperties().stringPropertyNames()
            .filter { it.startsWith("onestep.sample.") }
            .forEach { systemProperty(it, System.getProperty(it)) }
}

tasks.test {
    useJUnitPlatform()
    // Forward opt-in audio verification switches such as onestep.audio.deviceSmoke=true
    // and onestep.audio.forceNull=true into the forked test JVM.
    System.getProperties().stringPropertyNames()
            .filter { it.startsWith("onestep.audio.") }
            .forEach { systemProperty(it, System.getProperty(it)) }
    // JDK 27.0.1.0.3's C1/C2 compilers crash intermittently on invokedynamic-heavy
    // test code on this machine. The M1 suite is small; interpreted mode is stable.
    jvmArgs("-Xint")
    // Keep native font/allocator tests in separate JVMs; the shipped JDK 27 build is
    // unstable when several LWJGL-backed test classes share one process.
    forkEvery = 1
}