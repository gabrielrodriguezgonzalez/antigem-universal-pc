package ai.antigem.desktop

import java.net.HttpURLConnection
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * Detects a Windows clock that is far enough behind to reject freshly issued TLS certificates
 * (`CERT_NOT_YET_VALID: certificate is not yet valid`) while older certificates still validate. Compares the
 * local clock with the standard HTTP Date header of a trusted HTTPS host; any network failure is treated as
 * "cannot tell" so startup is never blocked or noisy offline.
 */
internal object DesktopClockCheck {
    private const val MAX_SKEW_MILLIS = 2 * 60 * 1000L

    fun isOutOfSync(): Boolean = runCatching {
        val connection = URI.create("https://github.com/").toURL()
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "HEAD"
            connection.connectTimeout = 5000
            connection.readTimeout = 8000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "AntiGem-Universal-PC")
            if (connection.responseCode !in 200..399) return false
            val header = connection.getHeaderField("Date") ?: return false
            val server = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            abs(System.currentTimeMillis() - server) > MAX_SKEW_MILLIS
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)
}
