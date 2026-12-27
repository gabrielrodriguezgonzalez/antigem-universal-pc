package ai.antigem.desktop

import ai.antigem.desktop.profile.DesktopRoots
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Crash and error log for the desktop app (`%LOCALAPPDATA%\AntiGem\logs\desktop.log` on Windows).
 * Nothing escapes to jpackage's launcher without a stack trace being saved first.
 */
internal object DesktopDiagnostics {
    private const val MAX_LOG_BYTES = 4L * 1024 * 1024
    private val lock = Any()
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    @Volatile private var logFile: Path? = null
    @Volatile private var installed = false

    val path: Path? get() = logFile

    fun install(roots: DesktopRoots) {
        val file = roots.data.resolve("logs").resolve("desktop.log")
        logFile = file
        runCatching {
            Files.createDirectories(file.parent)
            rotateIfNeeded(file)
        }
        if (!installed) {
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            if (previous !is CrashHandler) {
                Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous))
            }
        }
        report("app", "AntiGem desktop started (${System.getProperty("os.name")} ${System.getProperty("os.arch")})")
    }

    fun report(tag: String, message: String) {
        write(tag, message, null)
    }

    fun report(tag: String, error: Throwable) {
        write(tag, "${error::class.java.name}: ${error.message.orEmpty()}", error)
    }

    fun report(tag: String, message: String, error: Throwable?) {
        write(tag, message, error)
    }

    private fun write(tag: String, message: String, error: Throwable?) {
        val entry = buildString {
            append(LocalDateTime.now().format(timeFormat))
            append(" [").append(Thread.currentThread().name).append("] ")
            append(tag).append(": ").append(message)
            if (error != null) {
                append('\n')
                val out = StringWriter()
                error.printStackTrace(PrintWriter(out))
                val trace = out.toString()
                append(if (trace.length > 16_000) trace.take(16_000) + "\n…" else trace)
            }
            append('\n')
        }
        runCatching { System.err.print(entry) }
        synchronized(lock) {
            val file = logFile ?: return
            runCatching {
                rotateIfNeeded(file)
                Files.writeString(
                    file,
                    entry,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND,
                )
            }
        }
    }

    private fun rotateIfNeeded(file: Path) {
        if (!Files.isRegularFile(file)) return
        if (Files.size(file) <= MAX_LOG_BYTES) return
        val backup = file.resolveSibling(file.fileName.toString() + ".1")
        runCatching {
            Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            // If the old log cannot be moved, truncate it so the disk does not fill up.
            runCatching { Files.writeString(file, "", StandardCharsets.UTF_8) }
        }
    }

    private class CrashHandler(private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            report("uncaught:${thread.name}", error)
            runCatching { previous?.uncaughtException(thread, error) }
        }
    }
}
