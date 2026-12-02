package immo.customizer

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import immo.yamada.LockeryApplication
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BugReportProvider : FileProvider()

internal object BugReport {
    private const val LOG_LIMIT = 128 * 1024
    private val hosts = listOf(
        "com.android.systemui",
        "com.oplus.systemui.plugins",
    )
    private val logCommand = """
        set -o pipefail
        /system/bin/logcat -b main -b system -d -v threadtime -s ControlCentreGrid:V LSPosedFramework:V '*:S' |
            { grep -E ' ControlCentreGrid[[:space:]]*:| LSPosedFramework[[:space:]]*:.*\[immo\.yamada,ControlCentreGrid,' || [ "${'$'}?" -eq 1 ]; }
    """.trimIndent()

    data class Archive(val uri: Uri, val incomplete: Boolean)

    suspend fun createDiagnostics(
        context: LockeryApplication,
        modules: Map<String, String>,
        includeLogs: Boolean,
    ): Archive {
        val logs = if (includeLogs) moduleLogs(context) else null
        val packageManager = context.packageManager
        val systemPackages = hosts.associateWith { packageInfo(packageManager, it) }
        val moduleDetails = modules + context.xposedDiagnostics()
        return createArchive(context, "report") { archive ->
            archive.text("diagnostics.txt", buildString {
                appendLine("Yamada bug report")
                appendLine("Created: ${Instant.now()}")
                appendLine("App: ${version(packageInfo(packageManager, context.packageName))}")
                appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                appendLine("Firmware: ${Build.DISPLAY}")
                appendLine("Build fingerprint: ${Build.FINGERPRINT}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Security patch: ${Build.VERSION.SECURITY_PATCH}")
                for ((host, pkg) in systemPackages) {
                    appendLine("$host: ${version(pkg)}")
                    for (apk in apkPaths(pkg)) appendLine("  $apk")
                }
                appendLine()
                for ((key, value) in moduleDetails) appendLine("$key: $value")
                appendLine("Module logs: ${when {
                    !includeLogs -> "not requested"
                    logs == null -> "root access or logcat unavailable"
                    else -> "module-logs.txt"
                }}")
            })
            if (logs != null) archive.text("module-logs.txt", logs)
            includeLogs && logs == null
        }
    }

    suspend fun createSystemApks(context: Context): Archive = createArchive(context, "system-apks") { archive ->
        archive.setLevel(Deflater.NO_COMPRESSION)
        var incomplete = false
        var written = 0
        for (host in hosts) {
            currentCoroutineContext().ensureActive()
            val paths = apkPaths(packageInfo(context.packageManager, host))
            if (paths.isEmpty()) incomplete = true
            for (path in paths) {
                val source = File(path)
                if (archive.addApk(context, "system-apks/$host/${source.name}", source)) written++
                else incomplete = true
            }
        }
        if (written == 0) throw IOException("No system APKs were readable")
        incomplete
    }

    private suspend fun createArchive(
        context: Context,
        type: String,
        write: suspend (ZipOutputStream) -> Boolean,
    ): Archive {
        val directory = File(context.cacheDir, "bug-reports")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Could not create archive directory")
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
        directory.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        val file = File.createTempFile("yamada-$type-${LocalDate.now()}-", ".zip", directory)
        var complete = false
        try {
            val incomplete = ZipOutputStream(file.outputStream().buffered()).use { write(it) }
            currentCoroutineContext().ensureActive()
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.bugreport", file)
            complete = true
            return Archive(uri, incomplete)
        } finally {
            if (!complete) file.delete()
        }
    }

    private fun packageInfo(manager: PackageManager, name: String): PackageInfo? = try {
        manager.getPackageInfo(name, PackageManager.PackageInfoFlags.of(0))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun version(info: PackageInfo?): String =
        info?.let { "${it.versionName} (${it.longVersionCode})" } ?: "unavailable"

    private fun apkPaths(info: PackageInfo?): List<String> = info?.applicationInfo?.let { app ->
        (listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()).distinct()
    }.orEmpty()

    private suspend fun ZipOutputStream.addApk(context: Context, entry: String, source: File): Boolean {
        val direct = try {
            source.inputStream()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        if (direct != null) {
            direct.use { writeApk(entry, it) }
            return true
        }

        val staged = File.createTempFile("system-apk-", ".apk", context.cacheDir)
        try {
            val quotedPath = "'${source.absolutePath.replace("'", "'\\''")}'"
            if (!runRootCommand("exec /system/bin/cat $quotedPath", 60, staged) || staged.length() == 0L) {
                return false
            }
            staged.inputStream().use { writeApk(entry, it) }
            return true
        } finally {
            staged.delete()
        }
    }

    private suspend fun ZipOutputStream.writeApk(entry: String, input: InputStream) {
        val buffer = ByteArray(128 * 1024)
        putNextEntry(ZipEntry(entry))
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            write(buffer, 0, count)
        }
        closeEntry()
    }

    private suspend fun moduleLogs(context: Context): String? {
        val file = File.createTempFile("module-logcat-", ".txt", context.cacheDir)
        try {
            if (!runRootCommand(logCommand, 20, file)) return null
            return RandomAccessFile(file, "r").use { log ->
                val start = (log.length() - LOG_LIMIT).coerceAtLeast(0)
                log.seek(start)
                if (start > 0) log.readLine()
                val bytes = ByteArray((log.length() - log.filePointer).toInt())
                log.readFully(bytes)
                bytes.toString(Charsets.UTF_8).ifBlank { "No matching module logs in the recent buffer.\n" }
            }
        } catch (_: IOException) {
            return null
        } finally {
            file.delete()
        }
    }

    private fun ZipOutputStream.text(name: String, value: String) {
        putNextEntry(ZipEntry(name))
        write(value.toByteArray(Charsets.UTF_8))
        closeEntry()
    }
}
