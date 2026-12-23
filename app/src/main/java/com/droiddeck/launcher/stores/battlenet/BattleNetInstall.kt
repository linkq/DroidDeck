package com.droiddeck.launcher.stores.battlenet

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.runtime.BattleNet
import com.droiddeck.launcher.runtime.GuestCommand
import com.droiddeck.launcher.session.GameStorage
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.InstalledStoreGame
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreGameSidecar
import com.droiddeck.launcher.stores.StoreInstallRoot
import com.droiddeck.launcher.stores.StoreInstalls
import com.droiddeck.launcher.stores.StoreLanguage
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadStage
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object BattleNetInstall {
    private const val TAG = "BattleNetInstall"
    internal const val PROGRESS = "BNET_PROGRESS "
    internal const val STATE = "BNET_STATE "
    internal const val DONE = "BNET_DONE "
    internal const val ERROR = "BNET_ERROR "
    internal const val UID = "BNET_UID "
    private const val CN = "cn"
    internal const val BUILD_INFO = ".build.info"
    private const val CHECK_AGAIN_MS = 30 * 60_000L
    private const val START_WAIT_MS = 60_000L

    /** Blizzard serves China from battlenet.com.cn; its global version hostnames do not answer for that region. */
    internal fun versionsUrl(region: String, product: String): String =
        "https://" + (if (region == CN) "cn.version.battlenet.com.cn" else "$region.version.battle.net") +
            "/v2/products/$product/versions"

    internal val LOCALES = listOf(
        "enUS", "enGB", "esMX", "esES", "ptBR", "ptPT", "frFR", "deDE", "itIT", "ruRU", "jaJP", "koKR", "plPL", "trTR",
        "zhTW", "zhCN", "thTH", "arSA",
    )

    internal val checks = Executors.newSingleThreadExecutor { r -> Thread(r, "battlenet-updates") }
    internal val checkedAt = HashMap<String, Long>()

    val updates = mutableStateMapOf<String, Boolean>()

    fun updateKey(id: String, folder: File?): String = "$id@${folder?.absolutePath ?: ""}"

    /** Uids of installs DroidDeck asked the Agent for that have not finished; only those may be removed on cancel. Saved, as the download queue is. */
    private fun agentInstalls(context: Context) = context.applicationContext.getSharedPreferences("battlenet_agent_installs", Context.MODE_PRIVATE)

    internal fun agentInstalling(context: Context, uid: String): Boolean = agentInstalls(context).contains(uid)

    internal fun setAgentInstalling(context: Context, uid: String, on: Boolean) =
        agentInstalls(context).edit().apply { if (on) putBoolean(uid, true) else remove(uid) }.apply()

    fun product(id: String): String? = BattleNet.title(id)?.product

    internal fun product(id: String, region: String): String? =
        BattleNet.title(id)?.let { BattleNet.identity(it, region).product }

    internal fun ownsInstallingSidecar(record: StoreGameSidecar, title: BattleNet.Title): Boolean =
        record.store == Store.BATTLENET && record.state == StoreGameSidecar.STATE_INSTALLING && BattleNet.sameTitle(record.id, title.uid)

    internal fun installingRegion(record: StoreGameSidecar?, title: BattleNet.Title): String? =
        record?.takeIf { ownsInstallingSidecar(it, title) }
            ?.extra?.get(BattleNetDownload.REGION)?.lowercase(Locale.ROOT)?.takeIf { it in setOf("us", "eu", "kr", "cn") }

    internal fun installingRegion(folder: File, title: BattleNet.Title): String? =
        installingRegion(StoreGameSidecar.read(folder), title)

    fun headless(item: CatalogItem): Boolean = item.store == Store.BATTLENET && product(item.id) != null

    internal fun locale(locale: Locale): String {
        val language = locale.language.lowercase(Locale.ROOT)
        if (language == "zh") {
            val traditional = locale.script.equals("Hant", true) || locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO")
            return if (traditional) "zhTW" else "zhCN"
        }
        val exact = language + locale.country.uppercase(Locale.ROOT)
        return LOCALES.firstOrNull { it == exact } ?: LOCALES.firstOrNull { it.startsWith(language) } ?: "enUS"
    }

    internal fun country(locale: Locale): Pair<String, String> {
        val two = locale.country.uppercase(Locale.ROOT)
        val three = runCatching { locale.isO3Country.uppercase(Locale.ROOT) }.getOrDefault("")
        return if (two.matches(Regex("[A-Z]{2}")) && three.matches(Regex("[A-Z]{3}"))) three to two else "USA" to "US"
    }

    internal fun installLocale(zone: String, locale: Locale): Pair<String, String> =
        if (zone == "cn") "CHN" to "CN" else country(locale).first to zone.uppercase(Locale.ROOT)

    internal fun binds(context: Context): List<String> {
        GameStorage.effective(context)?.let { library ->
            if (!File(library.path).isDirectory) throw IllegalStateException(context.getString(R.string.game_sync_err_game_storage))
        }
        return StoreInstallRoot.guestBinds(context)
    }

    internal fun run(context: Context, args: List<String>, cancelled: AtomicBoolean?, onLine: (String) -> Unit): Int =
        GuestCommand.run(
            context, listOf(BattleNet.PROGRAM) + args, logName = "battlenet-agent",
            extraBinds = binds(context), fastPath = true, cancelled = cancelled, onLine = onLine,
        )

    fun enqueue(context: Context, item: CatalogItem, folder: File, update: Boolean = false) {
        val app = context.applicationContext
        val entry = DownloadEntry(
            Store.BATTLENET, item.id, item.title, cover = item.tallImageUrl ?: item.imageUrl,
            location = StoreInstallRoot.labelFor(app, folder),
        )
        DownloadQueue.enqueue(app, entry, {
            if (update) folder.parentFile?.parentFile?.let { com.droiddeck.launcher.stores.download.SavedQueue.remember(app, item, it) }
        }) { BattleNetInstaller(app, item, folder, update) }
    }

    internal class Cleanup {
        @Volatile var effectiveUid: String? = null
        @Volatile var registrationsBefore: Set<String>? = null
        @Volatile var agentStarted = false
        @Volatile var createdInstallingSidecar = false
    }

    /** The folder holding `.build.info`: an Agent install lists a WoW flavor's own folder, one level down. */
    fun gameRoot(folder: File): File =
        generateSequence(folder) { it.parentFile }.take(2).firstOrNull { File(it, BUILD_INFO).isFile } ?: folder

    /**
     * Whether more than one product is installed in a root (WoW's retail and Classic share one). The
     * store engine adopts a root as one game, with one sidecar, one listing and one uninstall, so a
     * shared root stays with the Agent.
     */
    internal fun sharedRoot(root: File): Boolean {
        val file = File(root, BUILD_INFO)
        if (!file.exists()) return false
        // A table that cannot be read or does not name its products is not proof of a single product.
        val rows = runCatching { file.readLines() }.getOrNull()?.filter { it.isNotBlank() && !it.startsWith("#") } ?: return true
        if (rows.isEmpty()) return true
        val product = rows[0].split('|').map { it.substringBefore('!') }.indexOf("Product")
        if (product < 0) return true
        val named = rows.drop(1).map { it.split('|').getOrNull(product).orEmpty() }
        // A row that names no product, or no row at all, is an unknown state, not a single product.
        if (named.any(String::isEmpty)) return true
        return named.distinct().size != 1
    }

    /** The language (`enUS`, `deDE`, …) a `.build.info` lists in its active row's tags; null when it names none. */
    internal fun localeOf(text: String): String? {
        val rows = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        if (rows.size < 2) return null
        val head = rows[0].split('|').map { it.substringBefore('!') }
        val tags = head.indexOf("Tags")
        val active = head.indexOf("Active")
        if (tags < 0) return null
        val row = rows.drop(1).map { it.split('|') }.firstOrNull { active < 0 || it.getOrNull(active) == "1" } ?: return null
        return Regex("(?<![A-Za-z])[a-z]{2}[A-Z]{2}(?![A-Za-z])").find(row.getOrNull(tags).orEmpty())?.value
    }

    /** The language a folder's game is installed in: its record's, else its `.build.info`'s (in the folder or the root above it). */
    internal fun installedLocale(folder: File, recorded: String?): String? =
        recorded?.takeIf { it.isNotEmpty() }
            ?: listOf(folder, gameRoot(folder)).distinct().firstNotNullOfOrNull { dir ->
                runCatching { localeOf(File(dir, BUILD_INFO).readText()) }.getOrNull()
            }

    /** The branch (`us`, `eu`, …) a `.build.info` lists, read on its own: it does not need a valid build key. */
    internal fun branchOf(text: String): String? {
        val rows = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        if (rows.size < 2) return null
        val head = rows[0].split('|').map { it.substringBefore('!') }
        val branch = head.indexOf("Branch")
        val active = head.indexOf("Active")
        if (branch < 0) return null
        val row = rows.drop(1).map { it.split('|') }.firstOrNull { active < 0 || it.getOrNull(active) == "1" } ?: return null
        return row.getOrNull(branch)?.takeIf { it.matches(Regex("[a-z]{2}")) }
    }

    fun update(context: Context, game: InstalledStoreGame) {
        val app = context.applicationContext
        if (BattleNetNative.ready() && !sharedRoot(gameRoot(game.folder)) &&
            BattleNetDownload.installedBranchAndLanguageKnown(updateItem(game, game.sidecar.id), gameRoot(game.folder))) {
            val item = updateItem(game, game.sidecar.id)
            val root = gameRoot(game.folder)
            val entry = DownloadEntry(Store.BATTLENET, item.id, item.title, cover = item.tallImageUrl ?: item.imageUrl, location = StoreInstallRoot.labelFor(app, root))
            DownloadQueue.enqueue(app, entry, {
                game.folder.parentFile?.parentFile?.let { com.droiddeck.launcher.stores.download.SavedQueue.remember(app, item, it) }
            }) { BattleNetDownload(app, item, root) }
            return
        }
        Thread({ updateAgent(app, game) }, "battlenet-update").start()
    }

    internal fun updateAgent(app: Context, game: InstalledStoreGame) {
        val registration = installRegistration(app, game)
        if (registration == null) {
            Log.w(TAG, "no Battle.net install matches ${game.folder}")
            StoresState.logLine("Battle.net: no registration matches ${game.folder.name}; update it from Battle.net")
            return
        }
        val item = updateItem(game, registration.uid, registration.folder)
        enqueue(app, item, game.folder, update = true)
    }

    internal fun updateItem(game: InstalledStoreGame, uid: String, agentFolder: File = game.folder) = CatalogItem(
        Store.BATTLENET, game.sidecar.id, game.sidecar.title, game.sidecar.hero, tallImageUrl = game.sidecar.cover, owned = true,
        // Taken from the entry the update was started from, not the disk: a record of ours that is later missing is then a failure, not an adoption.
        extra = mapOf(INSTALL_UID to uid, UPDATE_FOLDER to game.folder.absolutePath, AGENT_FOLDER to agentFolder.absolutePath) +
            (if (!game.sidecar.extra[BattleNetDownload.PRODUCT].isNullOrEmpty()) mapOf(ENGINE_UPDATE to "1") else emptyMap()),
    )

    internal fun updateFolder(item: CatalogItem): File? = item.extra[UPDATE_FOLDER]?.let(::File)

    internal fun isEngineUpdate(item: CatalogItem): Boolean = item.extra[ENGINE_UPDATE] == "1"

    internal const val ENGINE_UPDATE = "engineUpdate"
    internal const val INSTALL_UID = "installUid"
    internal const val UPDATE_FOLDER = "updateFolder"
    internal const val AGENT_FOLDER = "agentFolder"
    internal const val START_ACK = ".droiddeck-start-ack"
    internal const val STALLED = "stalled"

    internal fun registered(context: Context, id: String): BattleNet.Game? {
        val product = BattleNet.title(id)?.product
        return runCatching {
            BattleNet.games(context).firstOrNull { if (product != null) it.title.product == product else it.uid == id }
        }.getOrNull()
    }

    internal fun agentInstallUid(item: CatalogItem, title: BattleNet.Title? = BattleNet.title(item.id)): String? =
        item.extra[INSTALL_UID] ?: title?.agentInstallUid

    private fun registeredFolder(registration: BattleNet.Registration): File =
        generateSequence(registration.folder) { it.parentFile }.take(2).firstOrNull { dir ->
            StoreGameSidecar.read(dir)?.let {
                it.store == Store.BATTLENET && BattleNet.sameTitle(it.id, registration.title.uid) &&
                    (it.isInstalled || it.state == StoreGameSidecar.STATE_UPDATING)
            } == true
        } ?: registration.folder

    private fun displayFolders(registration: BattleNet.Registration): List<File> {
        val root = registeredFolder(registration)
        val flavor = registration.title.flavor
        return listOfNotNull(root, registration.folder, flavor?.let { File(root, it) }, flavor?.let { File(registration.folder, it) }).distinct()
    }

    internal fun installRegistration(context: Context, game: InstalledStoreGame): BattleNet.Registration? {
        val registrations = runCatching { BattleNet.registrations(context) }.getOrNull() ?: return null
        return registrations.firstOrNull {
            BattleNet.sameTitle(it.title.uid, game.sidecar.id) && displayFolders(it).any { folder -> sameFolder(folder, game.folder) }
        }
    }

    internal fun installUid(context: Context, game: InstalledStoreGame): String? = installRegistration(context, game)?.uid

    internal fun agentFolderFor(context: Context, uid: String, folder: File): File? {
        val registrations = runCatching { BattleNet.registrations(context) }.getOrNull() ?: return null
        return registrations.firstOrNull {
            it.uid.equals(uid, true) && displayFolders(it).any { candidate -> sameFolder(candidate, folder) }
        }?.folder
    }

    internal fun registrationKeys(context: Context, folder: File): Set<String>? {
        val registrations = runCatching { BattleNet.registrations(context) }.getOrNull() ?: return null
        return registrations.filter { sameFolder(it.folder, folder) }.map(::registrationKey).toSet()
    }

    internal fun newRegistration(context: Context, uid: String, folder: File, before: Set<String>): Boolean {
        val registrations = runCatching { BattleNet.registrations(context) }.getOrNull() ?: return false
        return registrations.any {
            it.uid.equals(uid, true) && sameFolder(it.folder, folder) && registrationKey(it) !in before
        }
    }

    private fun registrationKey(registration: BattleNet.Registration): String =
        registration.uid.lowercase() + "|" + canonical(registration.folder)

    private fun sameFolder(left: File, right: File): Boolean =
        left.absolutePath == right.absolutePath || canonical(left) == canonical(right)

    private fun canonical(file: File): String = runCatching { file.canonicalFile.absolutePath }.getOrDefault(file.absolutePath)

    fun uninstall(context: Context, game: InstalledStoreGame): Boolean {
        if (product(game.sidecar.id) == null || !BattleNet.installed(context)) return false
        val registration = installRegistration(context, game) ?: return false
        val folder = AddedGames.guestPath(context.applicationContext, registration.folder) ?: return false
        val done = agentUninstall(context, registration.uid, folder)
        if (done) StoresState.post { StoresState.notifyLibraryChanged(context.applicationContext) }
        return done
    }

    internal fun agentUninstall(context: Context, uid: String, folder: String? = null): Boolean {
        val stop = AtomicBoolean(false)
        val started = AtomicBoolean(false)
        val done = AtomicBoolean(false)
        val guard = Thread({
            try {
                Thread.sleep(START_WAIT_MS)
                if (!started.get()) stop.set(true)
            } catch (_: InterruptedException) {
            }
        }, "battlenet-uninstall-wait").apply { isDaemon = true; start() }
        val code = runCatching {
            run(context, listOf("agent-uninstall", uid) + listOfNotNull(folder), stop) { line ->
                if (line == STATE + "starting") started.set(true)
                if (line.startsWith(DONE)) done.set(true)
            }
        }.onFailure { Log.w(TAG, "uninstall $uid", it) }.getOrDefault(-1)
        guard.interrupt()
        Log.i(TAG, "uninstall $uid: ${if (done.get()) "done" else if (stop.get()) "Battle.net stayed busy" else "exit $code"}")
        return done.get()
    }

    internal fun buildKey(text: String): Pair<String, String>? {
        val rows = text.lines().filter { it.isNotBlank() }
        if (rows.size < 2) return null
        val head = rows[0].split('|').map { it.substringBefore('!') }
        val branch = head.indexOf("Branch")
        val active = head.indexOf("Active")
        val key = head.indexOf("Build Key")
        if (branch < 0 || key < 0) return null
        val row = rows.drop(1).map { it.split('|') }.firstOrNull { active < 0 || it.getOrNull(active) == "1" } ?: return null
        val region = row.getOrNull(branch)?.takeIf { it.matches(Regex("[a-z]{2}")) } ?: return null
        val build = row.getOrNull(key)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return null
        return region to build
    }

    internal fun latestBuild(text: String, region: String): String? {
        val rows = text.lines().filter { it.isNotBlank() && !it.startsWith("##") }
        if (rows.isEmpty()) return null
        val head = rows[0].split('|').map { it.substringBefore('!') }
        val at = head.indexOf("Region")
        val key = head.indexOf("BuildConfig")
        if (at < 0 || key < 0) return null
        return rows.drop(1).map { it.split('|') }.firstOrNull { it.getOrNull(at) == region }?.getOrNull(key)
            ?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
    }

    fun checkUpdate(context: Context, game: InstalledStoreGame, force: Boolean = false) = check(game.sidecar.id, game.folder, force)

    internal fun check(id: String, folder: File, force: Boolean, fetchText: (String) -> String = { fetch(it) }) {
        val title = BattleNet.title(id) ?: return
        val key = updateKey(id, folder)
        val now = System.currentTimeMillis()
        synchronized(checkedAt) {
            if (!force && now - (checkedAt[key] ?: 0L) < CHECK_AGAIN_MS) return
            checkedAt[key] = now
        }
        fun retryLater(clearKnown: Boolean = false) {
            synchronized(checkedAt) { if (checkedAt[key] == now) checkedAt.remove(key) }
            if (clearKnown) StoresState.post { updates.remove(key) }
        }
        checks.execute {
            var local = runCatching { buildKey(File(folder, BUILD_INFO).readText()) }.getOrNull()
                ?: return@execute retryLater()
            var retries = 1
            while (true) {
                val served = BattleNet.identity(title, local.first).product ?: return@execute retryLater()
                val latest = runCatching { latestBuild(fetchText(versionsUrl(local.first, served)), local.first) }
                    .onFailure { Log.w(TAG, "versions of $served: ${it.javaClass.simpleName}") }.getOrNull()
                    ?: return@execute retryLater()
                val current = runCatching { buildKey(File(folder, BUILD_INFO).readText()) }.getOrNull()
                    ?: return@execute retryLater()
                if (current != local) {
                    StoresState.post { updates.remove(key) }
                    if (retries-- <= 0) {
                        retryLater(clearKnown = true)
                        return@execute
                    }
                    local = current
                    continue
                }
                val behind = latest != current.second
                Log.i(TAG, "$id: ${if (behind) "update available" else "up to date"}")
                val at = System.currentTimeMillis()
                synchronized(checkedAt) { checkedAt[key] = maxOf(checkedAt[key] ?: 0L, at) }
                StoresState.post { if (behind) updates[key] = true else updates.remove(key) }
                return@execute
            }
        }
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "DroidDeck")
        }
        try {
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun failure(context: Context, reason: String?, code: Int): String {
        val detail = when {
            reason == null -> "exit $code"
            reason == "client" -> return context.getString(R.string.bnet_dl_client_first)
            reason == STALLED -> return context.getString(R.string.bnet_dl_stalled)
            reason == "agent 703" || reason?.contains("(error 703)") == true -> return context.getString(R.string.bnet_dl_folder_access)
            reason.startsWith("agent ") -> context.getString(R.string.bnet_dl_agent_error, reason.removePrefix("agent "))
            else -> reason.removePrefix("stopped ")
        }
        return context.getString(R.string.bnet_dl_failed, detail)
    }

    internal fun localeTag(context: Context): String = locale(StoreLanguage.localeFor(null, context))

    internal enum class Step { PREPARING, DOWNLOADING, APPLYING }

    internal fun step(state: Int, phase: Int, current: Long, total: Long): Step = when {
        state == DONE_STATE || phase == APPLY_PHASE || total > 0L && current >= total -> Step.APPLYING
        total > 0L -> Step.DOWNLOADING
        else -> Step.PREPARING
    }

    private const val DONE_STATE = 1004
    private const val APPLY_PHASE = 2000
}

internal class BattleNetInstaller(
    private val app: Context,
    private val item: CatalogItem,
    private val folder: File,
    private val update: Boolean,
    private val cleanup: BattleNetInstall.Cleanup = BattleNetInstall.Cleanup(),
    private val agentUninstall: (Context, String) -> Boolean = { context, uid ->
        val guest = AddedGames.guestPath(context.applicationContext, folder)
        guest != null && BattleNetInstall.agentUninstall(context, uid, guest)
    },
) : DownloadQueue.DownloadJob {
    private val cancelled = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val ended = java.util.concurrent.CountDownLatch(1)
    @Volatile private var completed = false
    private var before = 0L
    private var kept = -1L
    @Volatile private var registered: BattleNet.Game? = null

    override fun run(handle: DownloadQueue.JobHandle): String? {
        started.set(true)
        active.set(true)
        completed = false
        cleanup.effectiveUid = null
        cleanup.registrationsBefore = null
        cleanup.agentStarted = false
        cleanup.createdInstallingSidecar = false
        try {
            val result = if (cancelled.get()) null else work(handle)
            completed = result != null
            return result
        } finally {
            active.set(false)
            ended.countDown()
        }
    }

    private fun work(handle: DownloadQueue.JobHandle): String? {
        before = DownloadQueue.entry(handle.key)?.bytesTotal ?: 0L
        handle.stage(DownloadStage.MANIFEST, app.getString(R.string.bnet_dl_starting))
        if (!BattleNet.installed(app)) throw IllegalStateException(app.getString(R.string.bnet_dl_client_first))
        val title = BattleNet.title(item.id) ?: throw IllegalStateException(app.getString(R.string.bnet_dl_failed, item.id))
        val registered = (if (update) null else BattleNetInstall.registered(app, title.uid)).also { this.registered = it }
        val updating = update || registered != null
        val target = registered?.folder ?: folder
        if (!updating) {
            folder.mkdirs()
            val prepareFolder = item.extra[BattleNetInstall.AGENT_FOLDER]?.let(::File) ?: folder
            val prepareGuest = AddedGames.guestPath(app, prepareFolder)
                ?: throw IllegalStateException(app.getString(R.string.bnet_dl_failed, folder.path))
            val prepared = BattleNetInstall.run(app, listOf("agent-prepare", prepareGuest), cancelled) {}
            if (cancelled.get()) return null
            if (prepared != 0) throw IllegalStateException(app.getString(R.string.bnet_dl_failed, "agent prepare $prepared"))
        }
        val existing = if (updating) null else StoreGameSidecar.read(folder)
        if (!updating && existing == null && StoreGameSidecar.file(folder).exists()) {
            throw IllegalStateException(app.getString(R.string.bnet_dl_failed, "the install record could not be read"))
        }
        val pinned = BattleNetInstall.installingRegion(existing, title)
        val zone = pinned ?: BattleNetAuth.account(app)?.region ?: BattleNetAuth.signInRegion(app)
        val product = BattleNet.identity(title, zone).product ?: throw IllegalStateException(app.getString(R.string.bnet_dl_failed, item.id))
        val requested = item.extra[BattleNetInstall.INSTALL_UID]
            ?: if (zone == "cn") BattleNet.installUid(title, zone) else title.agentInstallUid
        val uid = registered?.installUid ?: requested
        val agentFolder = item.extra[BattleNetInstall.AGENT_FOLDER]?.let(::File)
            ?: (if (updating) BattleNetInstall.agentFolderFor(app, uid, target) else null)
            ?: target
        val guest = AddedGames.guestPath(app, agentFolder) ?: throw IllegalStateException(app.getString(R.string.bnet_dl_failed, folder.path))
        if (!updating) {
            val ours = existing != null && BattleNetInstall.ownsInstallingSidecar(existing, title)
            if (existing == null) {
                cleanup.createdInstallingSidecar = StoreInstalls.begin(
                    folder, Store.BATTLENET, title.uid, item.title, item.tallImageUrl ?: item.imageUrl, item.imageUrl,
                )
            }
            if (existing == null || ours) BattleNetDownload.pinInstallingRegion(folder, title, zone)
        }
        val (country, region) = BattleNetInstall.installLocale(zone, Locale.getDefault())
        val locale = if (zone == "cn") "zhCN" else BattleNetInstall.localeTag(app)
        val args = if (updating) listOf("agent-update", uid, guest)
        else listOf("agent-install", uid, product, guest, locale, country, region)
        var done: JSONObject? = null
        var reason: String? = null
        val code = BattleNetInstall.run(app, args, cancelled) { line ->
            when {
                line.startsWith(BattleNetInstall.PROGRESS) ->
                    runCatching { JSONObject(line.removePrefix(BattleNetInstall.PROGRESS)) }.getOrNull()?.let { progress(handle, it) }
                line == BattleNetInstall.STATE + "waiting" -> handle.stage(DownloadStage.MANIFEST, app.getString(R.string.bnet_dl_waiting))
                line == BattleNetInstall.STATE + "queued" -> handle.stage(DownloadStage.MANIFEST, app.getString(R.string.bnet_dl_queued))
                line == BattleNetInstall.STATE + "starting" -> {
                    if (!cleanup.agentStarted) {
                        cleanup.agentStarted = true
                        if (!updating) {
                            cleanup.registrationsBefore = BattleNetInstall.registrationKeys(app, folder)
                            BattleNetInstall.setAgentInstalling(app, uid, true)
                            runCatching { File(folder, BattleNetInstall.START_ACK).writeText("") }
                        }
                    }
                    handle.stage(DownloadStage.MANIFEST, app.getString(R.string.bnet_dl_starting))
                }
                line.startsWith(BattleNetInstall.UID) -> cleanup.effectiveUid = line.removePrefix(BattleNetInstall.UID).trim().takeIf { it.isNotEmpty() }
                line.startsWith(BattleNetInstall.DONE) -> {
                    done = runCatching { JSONObject(line.removePrefix(BattleNetInstall.DONE)) }.getOrNull()
                    done?.optString("uid")?.takeIf { it.isNotEmpty() }?.let { cleanup.effectiveUid = it }
                }
                line.startsWith(BattleNetInstall.ERROR) -> reason = line.removePrefix(BattleNetInstall.ERROR)
            }
        }
        if (cancelled.get()) return null
        if (done == null) throw IllegalStateException(BattleNetInstall.failure(app, reason, code))
        if (!updating) BattleNetInstall.setAgentInstalling(app, uid, false)
        if (!updating) StoreGameSidecar.read(folder)?.takeIf {
            BattleNetInstall.ownsInstallingSidecar(it, title)
        }?.let { StoreGameSidecar.file(folder).delete() }
        handle.log("Battle.net: ${item.title} ${if (updating) "updated" else "installed"} ${done?.optString("version").orEmpty()}".trimEnd())
        StoresState.post {
            BattleNetInstall.updates.remove(BattleNetInstall.updateKey(item.id, target))
            StoresState.notifyLibraryChanged(app)
        }
        BattleNetInstall.check(item.id, target, force = true)
        return target.absolutePath
    }

    private fun progress(handle: DownloadQueue.JobHandle, status: JSONObject) {
        val current = status.optLong("download_current", 0L)
        val total = status.optLong("download_total", 0L)
        when (BattleNetInstall.step(status.optInt("state", 0), status.optInt("phase", 0), current, total)) {
            BattleNetInstall.Step.PREPARING -> handle.stage(DownloadStage.MANIFEST, app.getString(R.string.stores_stage_checking))
            BattleNetInstall.Step.DOWNLOADING -> {
                if (kept < 0L) kept = (before - total).coerceAtLeast(0L)
                handle.progress(kept + current, kept + total)
            }
            BattleNetInstall.Step.APPLYING -> handle.stage(DownloadStage.INSTALL)
        }
    }

    override fun cancel(deleteFiles: Boolean) {
        cancelled.set(true)
        if (!deleteFiles || update) return
        val attemptUid = item.extra[BattleNetInstall.INSTALL_UID] ?: cleanup.effectiveUid
            ?: BattleNetInstall.agentInstallUid(item)
        val asked = attemptUid != null && BattleNetInstall.agentInstalling(app, attemptUid)
        if (!active.get() && !asked) {
            if (!started.get() && !cleanup.agentStarted && cleanup.registrationsBefore == null && !cleanup.createdInstallingSidecar &&
                folder.isDirectory && folder.list().isNullOrEmpty()) com.droiddeck.launcher.core.FileUtils.delete(folder)
            Log.i("BattleNetInstall", "cancelled install of ${item.id}: the attempt is no longer running; its registration is left for Battle.net")
            return
        }
        StoreInstalls.discard(app, folder, emptyList()) {
            val stopped = !started.get() || ended.await(END_WAIT_S, TimeUnit.SECONDS)
            if (!stopped) Log.w("BattleNetInstall", "the cancelled install of ${item.id} is still stopping")
            if (completed) {
                Log.i("BattleNetInstall", "cancelled install of ${item.id}: the attempt had finished; its registration is left for Battle.net")
            } else if (!stopped) {
                Log.i("BattleNetInstall", "cancelled install of ${item.id}: the attempt is still stopping; its record is left for Battle.net")
            } else {
                val recorded = item.extra[BattleNetInstall.INSTALL_UID] ?: cleanup.effectiveUid
                val before = cleanup.registrationsBefore
                val ours = asked || (recorded != null && cleanup.agentStarted && before != null &&
                    BattleNetInstall.newRegistration(app, recorded, folder, before))
                val gone = when {
                    recorded == null -> {
                        Log.w("BattleNetInstall", "cancelled install of ${item.id}: the driver did not report a uid; the registration is left for Battle.net")
                        false
                    }
                    !ours -> {
                        Log.w("BattleNetInstall", "cancelled install of ${item.id}: no new $recorded registration in ${folder.name}; left for Battle.net")
                        false
                    }
                    else -> agentUninstall(app, recorded)
                }
                if (gone && attemptUid != null) BattleNetInstall.setAgentInstalling(app, attemptUid, false)
                var droppedRecord = false
                if (cleanup.createdInstallingSidecar && !gone && !ours) {
                    val title = BattleNet.title(item.id)
                    val record = StoreGameSidecar.read(folder)
                    val owned = title != null && record != null && BattleNetInstall.ownsInstallingSidecar(record, title)
                    val onlyRecord = folder.listFiles()?.all {
                        it.name == StoreGameSidecar.FILE_NAME || it.name == BattleNetInstall.START_ACK
                    } == true
                    val noNewRegistration = if (cleanup.agentStarted) {
                        val after = BattleNetInstall.registrationKeys(app, folder)
                        before != null && after != null && after.all { it in before }
                    } else true
                    if (owned && noNewRegistration && (!cleanup.agentStarted || onlyRecord)) {
                        File(folder, BattleNetInstall.START_ACK).delete()
                        StoreGameSidecar.file(folder).delete()
                        droppedRecord = true
                        Log.i("BattleNetInstall", "cancelled install of ${item.id}: removed the attempt's installing record")
                    }
                }
                if (folder.isDirectory && (gone || folder.list().isNullOrEmpty())) com.droiddeck.launcher.core.FileUtils.delete(folder)
                val outcome = when {
                    gone -> "removed"
                    droppedRecord -> "removed its installing record"
                    else -> "left for Battle.net to remove"
                }
                Log.i("BattleNetInstall", "cancelled install of ${item.id}: $outcome")
            }
            false
        }
    }
}

private const val END_WAIT_S = 120L
