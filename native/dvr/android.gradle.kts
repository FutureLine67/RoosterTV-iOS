import javax.inject.Inject
import org.gradle.process.ExecOperations

// Uses the same FFmpeg release already packaged by Mobile's existing mpv dependency.
val dvrMpv = configurations.detachedConfiguration(dependencies.create(
    "io.github.abdallahmehiz:mpv-android-lib-android:${extra["dvrMpvVersion"]}@aar"
)).apply { isTransitive = false }
val dvrExtracted = layout.buildDirectory.dir("dvr/mpv")
val extractDvrMpv = tasks.register<Sync>("extractDvrFfmpeg") {
    from({ zipTree(dvrMpv.singleFile) }) { include("jni/**") }
    into(dvrExtracted)
}
abstract class DvrExecution {
    @get:Inject abstract val operations: ExecOperations
}
val dvrExecution = objects.newInstance<DvrExecution>().operations
val dvrSdk = File(extra["dvrSdk"] as String)
val dvrToolchain = File(dvrSdk, "ndk/${extra["dvrNdk"]}/build/cmake/android.toolchain.cmake")
val dvrBin = File(dvrSdk, "cmake/3.22.1/bin")
val dvrSuffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
val dvrSource = rootProject.file("native/dvr")
val dvrAllAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
val dvrRequestedAbis = providers.gradleProperty("android.injected.build.abi").orNull
    ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
require(dvrRequestedAbis.all { it in dvrAllAbis }) { "Unsupported detector ABI" }
val dvrAbis = dvrRequestedAbis.ifEmpty { dvrAllAbis }.distinct()
val dvrBuilds = dvrAbis.map { abi ->
    tasks.register("buildRecordingComskip${abi.replace("-", "_")}") {
        dependsOn(extractDvrMpv)
        val build = layout.buildDirectory.dir("dvr/build/$abi")
        val output = layout.buildDirectory.file("generated/dvr/jniLibs/$abi/libnuvio_comskip.so")
        inputs.files(fileTree(dvrSource) { include("CMakeLists.txt", "*.cpp", "sources/*.tgz") })
        inputs.dir(rootProject.file("androidApp/src/main/cpp/seekthumb/ffmpeg"))
        inputs.dir(dvrExtracted.map { it.dir("jni/$abi") })
        inputs.file(dvrToolchain)
        outputs.file(output)
        // Copied into locals so the configuration cache doesn't have to store the build script.
        val execOps = dvrExecution
        val cmake = File(dvrBin, "cmake$dvrSuffix")
        val ninja = File(dvrBin, "ninja$dvrSuffix")
        val source = dvrSource
        val toolchain = dvrToolchain
        val mpvLibs = dvrExtracted.map { it.dir("jni") }
        doLast {
            execOps.exec {
                commandLine(cmake, "-S", source, "-B", build.get().asFile, "-G", "Ninja",
                    "-DCMAKE_MAKE_PROGRAM=$ninja", "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
                    "-DANDROID_ABI=$abi", "-DANDROID_PLATFORM=android-24", "-DANDROID_STL=c++_static",
                    "-DCMAKE_BUILD_TYPE=Release", "-DMPV_LIBS=${mpvLibs.get().asFile}")
            }.assertNormalExitValue()
            execOps.exec {
                commandLine(cmake, "--build", build.get().asFile, "--target", "dvr", "-j", "2")
            }.assertNormalExitValue()
            val destination = output.get().asFile
            destination.parentFile.mkdirs()
            File(build.get().asFile, destination.name).copyTo(destination, overwrite = true)
        }
    }
}
tasks.named("preBuild") { dependsOn(dvrBuilds) }
