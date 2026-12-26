package ai.antigem.data.agent.opencode

import okhttp3.OkHttpClient

/** Platform-owned HTTP client, base URL and local-endpoint policy for one bridge generation. */
interface OpenCodeBridgeTransport {
    val httpClient: OkHttpClient
    fun baseHttpUrl(): String
    val perfEnabled: Boolean get() = false
    fun perfNet(what: String, size: Long, fetchMs: Long, decodeMs: Long) {}
    /** Whether [url] points at this app's own MCP endpoint on the bridge machine. */
    fun isLocalAppMcpEndpoint(url: String?): Boolean = false
}
