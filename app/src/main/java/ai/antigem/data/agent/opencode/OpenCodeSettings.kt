package ai.antigem.data.agent.opencode

import kotlinx.coroutines.flow.StateFlow

/** Platform-neutral OpenCode preferences contract consumed by [OpenCodeChatBackend]. */
interface OpenCodeSettings {
    /** "provider/model" for new chats; blank = OpenCode's default. */
    val model: StateFlow<String>
    /** Default agent id ("build", "plan" or the user's own). */
    val agent: StateFlow<String>
    /** [MODE_DEFAULT], [MODE_ASK] or [MODE_AUTO]. */
    val permissionMode: StateFlow<String>
    /** "provider/model" ids turned off in Settings → OpenCode → Providers: left out of the model picker. */
    val hiddenModels: StateFlow<Set<String>>
    /** Provider ids turned off: none of their models are in the picker (each model keeps its own on/off). */
    val hiddenProviders: StateFlow<Set<String>>
    /** Watchdog silence limit while waiting for the model, in seconds; 0 = off (let OpenCode's own timeout decide). */
    val responseTimeoutSec: StateFlow<Int>

    fun setResponseTimeoutSec(seconds: Int)
    fun setHiddenModels(ids: Set<String>)
    fun setHiddenProviders(ids: Set<String>)
    fun setModel(id: String)
    fun setAgent(id: String)
    fun setPermissionMode(mode: String)

    /** The provider chip last picked in the model picker (a provider id); blank = All. */
    fun pickerProvider(): String = ""
    fun setPickerProvider(id: String) {}

    /** The thinking level last picked for [modelId] (one of its OpenCode variants: "high", "none"…); null = its default. */
    fun variantFor(modelId: String): String? = null
    fun setVariant(modelId: String, variant: String?) {}

    companion object {
        const val DEFAULT_RESPONSE_TIMEOUT_SEC = 90

        /** OpenCode's own rules (its config and the agent's; most tools run without asking). */
        const val MODE_DEFAULT = "default"
        /** Ask before commands, file edits and web access; reading the project is allowed. */
        const val MODE_ASK = "ask"
        /** Allow everything without asking. */
        const val MODE_AUTO = "auto"

        val MODES = listOf(MODE_ASK, MODE_AUTO, MODE_DEFAULT)
    }
}
