package ai.antigem.desktop

import ai.antigem.i18n.I18n
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Remembers the language chosen on first run / Settings, so the chooser is only shown once. */
internal class LanguagePreference(private val file: Path) {
    fun read(): String? = runCatching {
        Files.readString(file).trim().takeIf { it in DesktopLanguage.SUPPORTED_IDS }
    }.getOrNull()

    fun write(id: String) {
        require(id in DesktopLanguage.SUPPORTED_IDS)
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, ".language-", ".tmp")
        try {
            Files.writeString(temp, id)
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}

/** One publisher for the process-wide L accessors, including edits to the active language. */
internal object DesktopLanguage {
    data class State(val id: String = "en", val rtl: Boolean = false, val version: Int = 0)

    data class Choice(val id: String, val nativeName: String, val englishName: String)

    /** Languages bundled in the desktop app (English is compiled in; Spanish ships as /i18n/es.json). */
    val CHOICES = listOf(
        Choice("en", "English", "English"),
        Choice("es", "Español", "Spanish"),
    )
    val SUPPORTED_IDS: Set<String> = CHOICES.map { it.id }.toSet()

    var state by mutableStateOf(State())
        private set

    /** Set by Main before the first window opens; null in tests. */
    var preference: LanguagePreference? = null

    private val packs by lazy { LanguagePacks.forCurrentUser() }
    private val changes = Mutex()

    fun savedId(): String? = preference?.read()

    suspend fun apply(id: String, source: LanguagePacks = packs): Boolean =
        change(id, activate = true) { source.load(id) }

    /** Apply a bundled language and persist it as the choice for the next launch. */
    suspend fun applyAndSave(id: String): Boolean {
        if (id !in SUPPORTED_IDS) return false
        return apply(id).also { applied ->
            if (applied) runCatching { preference?.write(id) }
        }
    }

    suspend fun saveUserPack(id: String, bytes: ByteArray, source: LanguagePacks = packs): Boolean =
        change(id, activate = false) { source.saveUserPack(id, bytes) }

    private suspend fun change(id: String, activate: Boolean, prepare: () -> LanguageTable): Boolean = changes.withLock {
        val next = try {
            withContext(Dispatchers.IO) { prepare() }
        } catch (_: IOException) {
            return@withLock false
        } catch (_: IllegalArgumentException) {
            return@withLock false
        }
        withContext(Dispatchers.Main.immediate) {
            if (activate || state.id == id) {
                I18n.pluralOf = next.pluralOf
                I18n.table = next.texts
                state = State(id, next.rtl, state.version + 1)
            }
        }
        true
    }
}
