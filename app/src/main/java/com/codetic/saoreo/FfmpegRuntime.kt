package com.codetic.saoreo

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import com.yausername.ffmpeg.FFmpeg
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val RUNTIME = "ffmpeg-runtime-v1"

/** The upstream FFmpeg archive expects these SONAMEs but does not package them. */
internal object FfmpegRuntime {
    @Synchronized
    fun initialize(context: Context) {
        FFmpeg.init(context)
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: throw IOException("No FFmpeg runtime for this device.")
        val directory = supportLibraries(context)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not prepare FFmpeg libraries.")
        for (name in listOf("libandroid-posix-semaphore.so", "libandroid-support.so", "libexpat.so.1", "libcrypto.so.3")) {
            val library = File(directory, name)
            if (library.isFile && library.length() > 0) continue
            val target = AtomicFile(library)
            val output = target.startWrite()
            try {
                context.assets.open("$RUNTIME/$abi/$name").use { it.copyTo(output) }
                target.finishWrite(output)
            } catch (failure: Throwable) {
                target.failWrite(output)
                throw failure
            }
        }
    }

    fun supportLibraries(context: Context) = File(context.noBackupFilesDir, RUNTIME)

    suspend fun runLocal(context: Context, arguments: List<String>, keepRunning: () -> Boolean = { true }): Boolean {
        val executable = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        withContext(Dispatchers.IO) { initialize(context) }
        return suspendCancellableCoroutine { result ->
            val child = AtomicReference<Process>()
            result.invokeOnCancellation { child.get()?.destroyForcibly() }
            thread(name = "saoreo-local-ffmpeg") {
                try {
                    if (!result.isActive) return@thread
                    if (!keepRunning()) throw IOException("Media preparation cancelled.")
                    val process = ProcessBuilder(listOf(executable.absolutePath) + arguments).apply {
                        environment()["LD_LIBRARY_PATH"] = listOf(supportLibraries(context),
                            File(packages, "ffmpeg/usr/lib"), File(context.applicationInfo.nativeLibraryDir))
                            .joinToString(":") { it.absolutePath }
                    }.redirectErrorStream(true).start()
                    child.set(process)
                    if (!result.isActive) process.destroyForcibly()
                    val drain = thread(name = "saoreo-ffmpeg-output", isDaemon = true) {
                        try {
                            process.inputStream.use { input ->
                                val buffer = ByteArray(4096)
                                while (input.read(buffer) >= 0) { /* Keep the child pipe draining. */ }
                            }
                        } catch (_: IOException) { /* The child may have been cancelled. */ }
                    }
                    while (!process.waitFor(150, TimeUnit.MILLISECONDS)) {
                        if (!result.isActive || !keepRunning()) throw IOException("Media preparation cancelled.")
                    }
                    drain.join()
                    if (result.isActive) result.resume(process.exitValue() == 0)
                } catch (failure: Exception) {
                    if (result.isActive) result.resumeWithException(failure)
                } finally { child.getAndSet(null)?.destroyForcibly() }
            }
        }
    }
}
