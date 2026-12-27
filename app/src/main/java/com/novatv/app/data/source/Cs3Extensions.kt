package com.novatv.app.data.source

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.util.Log
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.PluginData
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.extractorApis
import com.novatv.app.NovaApp
import com.novatv.app.data.AppConfig
import com.novatv.app.data.PowerFreeLinks
import dalvik.system.PathClassLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.random.Random

/**
 * Downloads and runs the .cs3 extensions listed by a CloudStream repo.json.
 * Files stay on the device; a newer version is fetched in the background and used from the next start.
 * An extension that does not work is skipped and never stops the app or the other extensions.
 * Two links may offer extensions with the same name: both are used, each on its own.
 */
object Cs3Extensions {
    private const val TAG = "Cs3"

    private class Entry(val name: String, val version: Int, val url: String, val hash: String)

    enum class State { INSTALLED, INSTALLING, DISABLED, REMOVED, DUPLICATE, DOWN, FAILED }

    /** One extension of a repo, as shown in Settings. */
    class Info(val name: String, val description: String, val url: String, val state: State, val problem: String, val hasSettings: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val loadLock = Mutex()

    /** Address of the extension file -> its sources. */
    private val loaded = ConcurrentHashMap<String, List<ContentProvider>>()
    /** Address of the extension file -> why it was skipped. */
    private val skipped = ConcurrentHashMap<String, String>()

    val providers: List<ContentProvider> get() = loaded.values.flatten().sortedBy { it.name }

    /** One line for the list details; empty when no repo.json was added. */
    fun summary(): String =
        if (loaded.isEmpty() && skipped.isEmpty()) ""
        else "الإضافات: ${loaded.size} شغّالة" + if (skipped.isEmpty()) "" else "، و${skipped.size} لا تعمل هنا"

    /** Hashes of the files already started. */
    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Link of a repo.json -> its name and the addresses of its extension lists. */
    private val repoNames = ConcurrentHashMap<String, String>()
    private val repoLists = ConcurrentHashMap<String, List<String>>()

    private val removedPrefs by lazy { NovaApp.instance.getSharedPreferences("aljoud_removed_extensions", Context.MODE_PRIVATE) }

    /** Deleted by the user: never installed again unless the user asks. */
    private fun isRemoved(url: String) = removedPrefs.contains(url)

    private val disabledPrefs by lazy { NovaApp.instance.getSharedPreferences("aljoud_disabled_extensions", Context.MODE_PRIVATE) }

    /** Switched off by the user, or after it closed the app: stays on the device but does not run. */
    private fun isDisabled(url: String) = disabledPrefs.contains(url)

    /** Names and lists of the repos, so one that is switched off can still be shown. */
    private val repoPrefs by lazy { NovaApp.instance.getSharedPreferences("aljoud_repos", Context.MODE_PRIVATE) }

    /** Address of the extension file -> the running extension. */
    private val plugins = ConcurrentHashMap<String, BasePlugin>()
    @Volatile private var starting: String? = null

    private val folder by lazy {
        File(NovaApp.instance.filesDir, "extensions").apply {
            mkdirs()
            // Clean up blocked plugins cached by older versions so updating alone fixes the crash.
            listFiles()?.filter { it.name.endsWith(".cs3") && isBlockedName(it.name) }?.forEach { f ->
                runCatching { f.setWritable(true); f.delete() }
            }
        }
    }

    /** Non-content plugins (like WatchParty) hook the CloudStream app screens and crash outside it. */
    private fun isBlockedName(text: String): Boolean {
        val s = text.lowercase()
        return "watchparty" in s
    }

    private val client by lazy {
        Http.client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Starts loading the extensions of a repo.json without making the caller wait. */
    fun addRepository(link: String, repo: JSONObject) {
        // A download that ends after the user deleted or disabled the link must not bring it back.
        if (link !in PowerFreeLinks.enabled(NovaApp.instance)) return
        repoNames[link] = repo.optString("name").ifBlank { "CloudStream" }
        jobs.compute(link) { _, old ->
            if (old != null) old
            else scope.launch {
                val lists = repo.optJSONArray("pluginLists") ?: return@launch
                val urls = (0 until lists.length()).map { lists.optString(it) }.filter { it.startsWith("http") }
                repoLists[link] = urls
                repoPrefs.edit().putString("name:$link", repoNames[link]).putString("lists:$link", urls.joinToString("\n")).apply()
                val saved = urls.associateWith { url -> runCatching { listFile(url).readText() }.getOrDefault("") }
                val known = saved.values.flatMap { read(it) }
                install(link, known)
                if (known.isEmpty()) update(link, urls) else scope.launch { update(link, urls) }
            }
        }
    }

    /** True while any repository job is still downloading or starting extensions. */
    val isLoading: Boolean get() = jobs.values.any { it.isActive }

    /** Waits for the extensions being loaded, but not forever: late ones show at the next refresh. */
    suspend fun awaitReady(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { jobs.values.toList().joinAll() }
    }

    private fun listsOf(link: String): List<String> =
        repoLists[link] ?: repoPrefs.getString("lists:$link", null)?.split("\n")?.filter { it.isNotBlank() }.orEmpty()

    /** Stops the extensions of a link the user switched off, except those another link also offers. */
    fun stopRepository(link: String, deleteFiles: Boolean = false) {
        val gone = entriesOf(listsOf(link))
        jobs.remove(link)?.cancel()
        repoLists.remove(link)
        val kept = entriesOf(repoLists.values.flatten()).map { it.url }.toSet()
        gone.filter { it.url !in kept }.forEach { stop(it, deleteFiles) }
        Repo.clearCache()
    }

    /** Forgets a deleted link, with its extensions and what the user chose for them. */
    fun removeRepository(link: String) {
        val urls = entriesOf(listsOf(link)).map { it.url }
        stopRepository(link, deleteFiles = true)
        repoNames.remove(link)
        repoPrefs.edit().remove("name:$link").remove("lists:$link").apply()
        val kept = PowerFreeLinks.all(NovaApp.instance).filter { it != link }.flatMap { entriesOf(listsOf(it)) }.map { it.url }.toSet()
        removedPrefs.edit().apply { (urls - kept).forEach { remove(it) } }.apply()
        disabledPrefs.edit().apply { (urls - kept).forEach { remove(it) } }.apply()
    }

    private fun entriesOf(lists: List<String>) =
        lists.flatMap { read(runCatching { listFile(it).readText() }.getOrDefault("")) }

    private fun stop(e: Entry, deleteFiles: Boolean) {
        loaded.remove(e.url)
        skipped.remove(e.url)
        running.remove(e.hash)
        plugins.remove(e.url)?.let { unregister(it) }
        PluginManager.installed.remove(e.url)
        if (!deleteFiles) return
        val safe = safeName(e)
        folder.listFiles { f -> f.name.startsWith("$safe-") }?.forEach { it.delete() }
    }

    /** Takes back everything the extension added, as CloudStream does, so it can be started again. */
    private fun unregister(plugin: BasePlugin) {
        runCatching { plugin.beforeUnload() }
        APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == plugin.filename } }
        extractorApis.withLock { extractorApis.removeAll { it.sourcePlugin == plugin.filename } }
    }

    // ---------------------------------------------------------------- for the settings screens

    /** Null when the link is not a repo.json, or was never read. */
    fun repoName(link: String): String? = repoNames[link] ?: repoPrefs.getString("name:$link", null)

    /** Every extension the repo lists, with what happened to it. Reads files: not for the main thread. */
    fun extensions(link: String): List<Info> {
        val busy = jobs[link]?.isActive == true
        return listsOf(link).flatMap { list ->
            val arr = runCatching { JSONArray(listFile(list).readText().trimStart('\uFEFF')) }.getOrNull() ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { o ->
                val url = o.optString("url")
                val name = o.optString("name").ifBlank { o.optString("internalName") }
                if (name.isBlank() || url.isBlank()) return@mapNotNull null
                val state = when {
                    isRemoved(url) -> State.REMOVED
                    isDisabled(url) -> State.DISABLED
                    loaded.containsKey(url) -> State.INSTALLED
                    o.optInt("status", 1) == 0 -> State.DOWN
                    skipped.containsKey(url) -> State.FAILED
                    o.optString("fileHash").let { it.isNotBlank() && it in running } -> State.DUPLICATE
                    busy -> State.INSTALLING
                    else -> State.DISABLED // the whole repo is off
                }
                Info(name, if (o.isNull("description")) "" else o.optString("description"), url, state,
                    skipped[url].orEmpty(), (plugins[url] as? Plugin)?.openSettings != null)
            }
        }.distinctBy { it.url }
    }

    private fun entry(link: String, url: String) = entriesOf(listsOf(link)).firstOrNull { it.url == url }

    /** Deletes one extension for good. */
    fun remove(link: String, url: String) {
        removedPrefs.edit().putBoolean(url, true).apply()
        entry(link, url)?.let { stop(it, deleteFiles = true) }
        Repo.clearCache()
    }

    /** Switches one extension off; its file stays. */
    fun disable(link: String, url: String) {
        disabledPrefs.edit().putBoolean(url, true).apply()
        entry(link, url)?.let { stop(it, deleteFiles = false) }
        Repo.clearCache()
    }

    /** Starts an extension that was deleted, switched off, or did not work. */
    suspend fun enable(link: String, url: String) {
        removedPrefs.edit().remove(url).apply()
        disabledPrefs.edit().remove(url).apply()
        entry(link, url)?.let { install(link, listOf(it)) }
        Repo.clearCache()
    }

    /** Opens the extension's own settings, on the screen given. */
    fun openSettings(url: String, screen: Context) {
        (plugins[url] as? Plugin)?.openSettings?.invoke(screen)
    }

    /** Called while the app is closing because of [error]: the extension that caused it does not run again by itself. */
    fun disableAfterCrash(error: Throwable) {
        val classes = generateSequence(error) { it.cause }.take(5).flatMap { it.stackTrace.asSequence() }.map { it.className }.toSet()
        val guilty = plugins.entries.firstOrNull { (_, plugin) ->
            val loader = plugin.javaClass.classLoader
            classes.any { name -> runCatching { Class.forName(name, false, loader).classLoader === loader }.getOrDefault(false) }
        }?.key ?: return
        disabledPrefs.edit().putBoolean(guilty, true).commit()
    }

    private fun listFile(url: String) = File(folder, "list-${url.hashCode()}.json")

    private suspend fun update(link: String, urls: List<String>) {
        val before = loaded.size
        for (url in urls) {
            val text = runCatching { fetch(url).decodeToString() }
                .onFailure { Log.w(TAG, "$url: ${it.message}") }.getOrNull() ?: continue
            val entries = read(text)
            if (entries.isEmpty()) continue
            runCatching { listFile(url).writeText(text) }
            install(link, entries)
        }
        if (loaded.size != before) {
            Repo.clearCache()
        }
    }

    private fun read(text: String): List<Entry> = runCatching {
        val arr = JSONArray(text.trimStart('\uFEFF'))
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { o ->
            val name = o.optString("internalName").ifBlank { o.optString("name") }
            val url = o.optString("url")
            when {
                name.isBlank() || !url.startsWith("http") -> null
                isBlockedName(name) || isBlockedName(url) -> null.also { skipped[url] = "مكوّن يعتمد على واجهة CloudStream وليس مصدر محتوى" }
                o.optInt("status", 1) == 0 -> null.also { skipped[url] = "marked as down by its author" }
                else -> Entry(name, o.optInt("version", 1), url, o.optString("fileHash"))
            }
        }
    }.onFailure { Log.w(TAG, "list: ${it.message}") }.getOrDefault(emptyList())

    /** Downloads what is missing, several at a time, then starts the extensions one by one. */
    private suspend fun install(link: String, entries: List<Entry>) {
        val limit = Semaphore(4)
        val files = coroutineScope {
            entries.filterNot { isRemoved(it.url) || isDisabled(it.url) }.distinctBy { it.hash.ifBlank { it.url } }.map { e ->
                async {
                    limit.withPermit {
                        e to runCatching { fileOf(e) }.onFailure { skip(e, it) }.getOrNull()
                    }
                }
            }.awaitAll()
        }
        loadLock.withLock {
            var addedAny = false
            var lastNotify = 0L
            for ((e, file) in files) {
                if (file == null || loaded.containsKey(e.url)) continue
                // Deleted or switched off while it was downloading.
                if (isRemoved(e.url) || isDisabled(e.url) || !jobs.containsKey(link)) continue
                // The very same file from another link would only show everything twice.
                if (e.hash.isNotBlank() && !running.add(e.hash)) continue
                try {
                    // Some add no source of their own: they help the others to open their links.
                    loaded[e.url] = start(e, file).map { Cs3Provider(it, nameFor(e, it.name)) }
                    skipped.remove(e.url)
                    PluginManager.installed[e.url] = PluginData(e.name, e.url, true, file.absolutePath, e.version)
                    Log.i(TAG, "STARTED ${e.name}: ${loaded[e.url]?.size} sources")
                    addedAny = true
                    // Drop the cached partial home list as sources arrive so the UI picks them up.
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 8_000) { Repo.clearCache(); lastNotify = now }
                } catch (t: Throwable) {
                    // LinkageError too: some extensions need parts that only the CloudStream app has.
                    plugins.remove(e.url)?.let { unregister(it) }
                    running.remove(e.hash) // so it can be tried again
                    skip(e, t)
                }
            }
            if (addedAny) {
                Repo.clearCache()
                // Some extensions finish their work only after this.
                MainActivity.mainPluginsLoadedEvent.invoke(false)
                MainActivity.afterPluginsLoadedEvent.invoke(false)
            }
        }
    }

    /**
     * A title finds its source by name, so a second "xxy" is shown as "xxy 2". The name is remembered:
     * favorites must open in the same extension whichever link answers first next time.
     */
    private fun nameFor(e: Entry, wanted: String): String {
        val names = NovaApp.instance.getSharedPreferences("aljoud_extension_names", Context.MODE_PRIVATE)
        val key = "${e.url}|$wanted"
        names.getString(key, null)?.let { return it }
        val taken = names.all.values.toSet()
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted $it" }.first { it !in taken }
        names.edit().putString(key, name).apply()
        return name
    }

    private fun skip(e: Entry, why: Throwable) {
        Log.w(TAG, "SKIPPED ${e.name} (${e.url})", why)
        if (!loaded.containsKey(e.url)) skipped[e.url] = explain(why)
    }

    /** Why an extension did not start, for the settings screen. */
    private fun explain(why: Throwable): String {
        val all = generateSequence(why) { it.cause }.take(6).toList()
        val missing = all.firstOrNull { it is LinkageError || it is ReflectiveOperationException && it.message != null }
        return when {
            all.any { it is java.io.IOException } || why.message?.startsWith("HTTP") == true -> "تعذّر التحميل: ${why.message}"
            missing != null -> "تحتاج جزءًا غير موجود في هذا التطبيق: ${missing.message.orEmpty().take(120)}"
            else -> "خطأ عند التشغيل: ${all.last().let { it.message ?: it.javaClass.simpleName }.take(120)}"
        }
    }

    private fun safeName(e: Entry) =
        e.name.replace(Regex("[^A-Za-z0-9._-]"), "_") + "-" + Integer.toHexString(e.url.hashCode())

    private suspend fun fileOf(e: Entry): File {
        val safe = safeName(e)
        val file = File(folder, "$safe-${e.version}.cs3")
        if (file.exists()) return file
        val bytes = fetch(e.url)
        if (e.hash.startsWith("sha256-") && !e.hash.endsWith(sha256(bytes))) error("the file is not the published one")
        val temp = File(folder, "$safe.tmp")
        temp.delete() // a read-only leftover could not be written again
        temp.writeBytes(bytes)
        // Android 14 refuses to run code from a file that can still be changed.
        temp.setReadOnly()
        if (!temp.renameTo(file)) error("could not save the file")
        folder.listFiles { f -> f.name.startsWith("$safe-") && f != file }?.forEach { it.delete() }
        return file
    }

    /** GitHub turns away some requests when many files are asked for at once: wait and ask again. */
    private suspend fun fetch(url: String): ByteArray {
        var wait = 1_000L
        repeat(RETRIES) {
            try { return fetchOnce(url) } catch (e: BusyException) { Log.i(TAG, "$url: ${e.message}, again in $wait ms") }
            catch (e: java.io.IOException) { Log.i(TAG, "$url: $e, again in $wait ms") }
            delay(wait + Random.nextLong(1_000))
            wait *= 2
        }
        return fetchOnce(url)
    }

    private class BusyException(message: String) : Exception(message)
    private const val RETRIES = 4

    private fun fetchOnce(url: String): ByteArray =
        client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.code == 429 || resp.code >= 500) throw BusyException("HTTP ${resp.code}")
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.bytes() ?: error("empty file")
        }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun start(e: Entry, file: File): List<MainAPI> {
        // CloudStream gives extensions the open screen, and some insist on one.
        val ctx: Context = NovaApp.currentActivity ?: NovaApp.instance
        val manifest = ZipFile(file).use { zip ->
            val entry = zip.getEntry("manifest.json") ?: error("no manifest.json")
            JSONObject(zip.getInputStream(entry).use { it.readBytes().decodeToString() })
        }
        val loader = PathClassLoader(file.absolutePath, ctx.classLoader)
        val plugin = loader.loadClass(manifest.getString("pluginClassName")).getDeclaredConstructor().newInstance() as BasePlugin
        plugin.filename = file.absolutePath
        if (manifest.optBoolean("requiresResources") && plugin is Plugin) plugin.resources = resourcesOf(ctx, file)
        plugins[e.url] = plugin
        return run(plugin, ctx)
    }

    /** Runs an extension and returns the sources it registered. */
    internal fun run(plugin: BasePlugin, ctx: Context): List<MainAPI> {
        com.lagradost.api.setContext(ctx.applicationContext)
        newPipe
        if (plugin is Plugin) plugin.load(ctx) else plugin.load()
        return APIHolder.allProviders.toList().filter { it.sourcePlugin == plugin.filename }.distinctBy { it.name } // twice after delete + install
    }

    /** YouTube extensions use the NewPipe library and expect the app to give it a way to download. */
    private val newPipe by lazy {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Response {
                val body = request.dataToSend()?.toRequestBody()
                val call = okhttp3.Request.Builder().url(request.url()).method(request.httpMethod(), body)
                    .header("User-Agent", AppConfig.userAgent())
                request.headers().forEach { (name, values) ->
                    call.removeHeader(name)
                    values.forEach { call.addHeader(name, it) }
                }
                return client.newCall(call.build()).execute().use { r ->
                    if (r.code == 429) throw ReCaptchaException("Too many requests", request.url())
                    Response(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
                }
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun resourcesOf(ctx: Context, file: File): Resources {
        val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
        AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(assets, file.absolutePath)
        return Resources(assets, ctx.resources.displayMetrics, ctx.resources.configuration)
    }
}
