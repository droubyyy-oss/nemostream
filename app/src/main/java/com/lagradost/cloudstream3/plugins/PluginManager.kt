package com.lagradost.cloudstream3.plugins

/** See CloudStreamApp.kt. */
data class PluginData(
    val internalName: String,
    val url: String?,
    val isOnline: Boolean,
    val filePath: String,
    val version: Int,
)

/** See CloudStreamApp.kt. This app installs extensions itself (Cs3Extensions); here they can only ask what is there. */
object PluginManager {
    internal val installed = java.util.concurrent.ConcurrentHashMap<String, PluginData>()

    /** File of the extension -> the extension. */
    val plugins: MutableMap<String, BasePlugin> = java.util.concurrent.ConcurrentHashMap()
    /** Address of the extension -> the extension. */
    val urlPlugins: MutableMap<String, BasePlugin> = java.util.concurrent.ConcurrentHashMap()

    fun getPluginsOnline(): Array<PluginData> = installed.values.toTypedArray()
    fun getPluginsLocal(): Array<PluginData> = emptyArray()
    fun unloadPlugin(absolutePath: String) {}
}
