package immo.customizer

import android.app.ActivityManager
import android.app.ApplicationExitInfo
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
        "com.oplus.wallpapers",
        "com.oplus.keyguard.style.widgets",
    )
    private val logCommand = """
        set -o pipefail
        /system/bin/logcat -b main -b system -d -v threadtime -s ControlCentreGrid:V Lockery:V LSPosedFramework:V '*:S' |
            { grep -E ' (ControlCentreGrid|Lockery)[[:space:]]*:| LSPosedFramework[[:space:]]*:.*\[immo\.yamada,(ControlCentreGrid|Lockery),' || [ "${'$'}?" -eq 1 ]; }
    """.trimIndent()

    private fun crashCommand(process: String) = """
        set -o pipefail
        /system/bin/logcat -b crash -d -v threadtime -s AndroidRuntime:E '*:S' |
            awk -v process='$process' '
                /FATAL EXCEPTION:/ { active[$3]=0; header[$3]=$0; next }
                /Process: / {
                    name=$0
                    sub(/^.*Process: /, "", name)
                    sub(/,[[:space:]]+PID:.*$/, "", name)
                    active[$3]=(name == process || index(name, process ":") == 1)
                    if (active[$3] && $3 in header) print header[$3]
                }
                active[$3] { print }
            '
    """.trimIndent()
    private val systemUiDropBoxCommand = """
        set -o pipefail
        for tag in system_app_crash data_app_crash system_app_wtf; do
            /system/bin/dumpsys -t 6 dropbox --print "${'$'}tag" || exit 1
            echo "========================================"
        done |
            awk '
                function flush() { if (systemui) printf "%s", entry; entry=""; systemui=0 }
                /^========================================/ { flush() }
                { entry=entry $0 "\n" }
                /^(Process|Package|Subject): com\.android\.systemui([[:space:],:]|$)/ { systemui=1 }
                END { flush() }
            '
    """.trimIndent()

    private val systemUiTilesCommand = """
        set -o pipefail
        /system/bin/logcat -b main -b system -d -v threadtime -s 'SystemUi--QuickSettings:V' '*:S' |
            { grep -E '(TileEditViewModel|TileEditInteractor|EditablePluginViewHolder|TileOperationHintAction).*innerFake_device' ||
                [ "$?" -eq 1 ]; }
    """.trimIndent()

    data class Archive(val uri: Uri, val incomplete: Boolean)

    suspend fun createDiagnostics(
        context: LockeryApplication,
        modules: Map<String, String>,
        includeLogs: Boolean,
    ): Archive {
        val logs = if (includeLogs) readDiagnosticLog(context, logCommand) else null
        val crashes = if (includeLogs) readDiagnosticLog(context, crashCommand("com.android.systemui")) else null
        val appCrashes = if (includeLogs) readDiagnosticLog(context, crashCommand(context.packageName)) else null
        val appExits = if (includeLogs) appExitHistory(context) else null
        val persistedCrashes = if (includeLogs) readDiagnosticLog(context, systemUiDropBoxCommand) else null
        val tileLogs = if (includeLogs) readDiagnosticLog(context, systemUiTilesCommand) else null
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
                if (includeLogs) {
                    appendLine("SystemUI crash buffer: " + if (crashes == null) "unavailable" else "systemui-crashes.txt")
                    appendLine("Yamada crash buffer: " + if (appCrashes == null) "unavailable" else "yamada-crashes.txt")
                    appendLine("Yamada exit history: " + if (appExits == null) "unavailable" else "yamada-exits.txt")
                    appendLine("SystemUI DropBox: " + if (persistedCrashes == null) "unavailable" else "systemui-dropbox.txt")
                    appendLine("My Devices system logs: " + if (tileLogs == null) "unavailable" else "systemui-my-devices.txt")
                }
            })
            if (logs != null) archive.text("module-logs.txt", logs.ifBlank { "No matching module logs.\n" })
            if (crashes != null) archive.text("systemui-crashes.txt", crashes.ifBlank { "No SystemUI crashes in logcat.\n" })
            if (appCrashes != null) archive.text("yamada-crashes.txt", appCrashes.ifBlank { "No Yamada crashes in logcat.\n" })
            if (appExits != null) archive.text("yamada-exits.txt", appExits.ifBlank { "No retained Yamada crashes or ANRs.\n" })
            if (persistedCrashes != null) archive.text("systemui-dropbox.txt",
                persistedCrashes.ifBlank { "No retained SystemUI crashes in Android DropBox.\n" })
            if (tileLogs != null) archive.text("systemui-my-devices.txt",
                tileLogs.ifBlank { "No matching My Devices system logs.\n" })
            includeLogs && (logs == null || crashes == null || appCrashes == null || appExits == null ||
                persistedCrashes == null || tileLogs == null)
        }
    }

    private fun appExitHistory(context: Context): String? = try {
        val manager = context.getSystemService(ActivityManager::class.java)
        manager?.getHistoricalProcessExitReasons(context.packageName, 0, 32)
            ?.mapNotNull { exit ->
                val reason = when (exit.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Java crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    else -> return@mapNotNull null
                }
                "${Instant.ofEpochMilli(exit.timestamp)} ${exit.processName} (PID ${exit.pid}): $reason\n"
            }?.joinToString("")
    } catch (_: RuntimeException) {
        null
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

    private suspend fun readDiagnosticLog(context: Context, command: String): String? {
        val file = File.createTempFile("module-logcat-", ".txt", context.cacheDir)
        try {
            if (!runRootCommand(command, 20, file)) return null
            return RandomAccessFile(file, "r").use { log ->
                val start = (log.length() - LOG_LIMIT).coerceAtLeast(0)
                log.seek(start)
                if (start > 0) log.readLine()
                val bytes = ByteArray((log.length() - log.filePointer).toInt())
                log.readFully(bytes)
                bytes.toString(Charsets.UTF_8)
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
