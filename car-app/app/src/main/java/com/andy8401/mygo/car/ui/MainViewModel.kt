package com.andy8401.mygo.car.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.andy8401.mygo.car.bridge.AppUpdater
import com.andy8401.mygo.car.bridge.GoBridge
import com.andy8401.mygo.car.bridge.PluginInstaller
import com.andy8401.mygo.car.bridge.PluginCatalog
import com.andy8401.mygo.car.BuildVersion
import com.andy8401.mygo.car.data.AppSettings
import com.andy8401.mygo.car.data.Account
import com.andy8401.mygo.car.data.Browse
import com.andy8401.mygo.car.data.BrowseItem
import com.andy8401.mygo.car.data.FavoriteItem
import com.andy8401.mygo.car.data.FavoriteStore
import com.andy8401.mygo.car.data.Json
import com.andy8401.mygo.car.data.LyricsText
import com.andy8401.mygo.car.data.MusicRepository
import com.andy8401.mygo.car.data.NavItem
import com.andy8401.mygo.car.data.PlayerState
import com.andy8401.mygo.car.data.PluginOrigin
import com.andy8401.mygo.car.data.PluginSetting
import com.andy8401.mygo.car.data.PluginUpdate
import com.andy8401.mygo.car.data.SearchResult
import com.andy8401.mygo.car.data.Section
import com.andy8401.mygo.car.data.SignInPrompt
import com.andy8401.mygo.car.data.SourceInfo
import com.andy8401.mygo.car.data.Track
import com.andy8401.mygo.car.data.UiStateStore
import com.andy8401.mygo.car.data.toFavorite
import com.andy8401.mygo.car.player.PlaybackHolder
import com.andy8401.mygo.car.player.PlaybackMetadataStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One state holder for the whole car UI. Go owns playback truth; the UI only
 *  renders snapshots and forwards user actions. */
class MainViewModel : ViewModel() {

    enum class Page { HOME, BROWSE, SEARCH, LIBRARY, PLUGINS, COMMUNITY, SETTINGS, SUPPORT }

    /** Snapshot of the screen a detail page was opened from, so BACK can step
     *  back through nested folders to the original category. */
    data class BrowseBackEntry(
        val page: Page,
        val browse: Browse?,
        val activeNav: NavItem?
    )

    /** The two panes of the now-playing screen. */
    enum class PlayerPane { LYRICS, QUEUE }

    /** A published app release that is newer than [BuildVersion.Name]. */
    data class AppUpdateInfo(
        val version: String,
        val notes: String,
        val downloadUrl: String,
        val pageUrl: String,
        val assetName: String
    )

    /** One row of the plugin manager: the loaded plugin plus where it came from
     *  and whether GitHub offers a newer release. */
    data class PluginRow(
        val id: String,
        val name: String,
        val version: String,
        /** Empty for a plugin installed from a local zip. */
        val repo: String = "",
        val settingCount: Int = 0,
        val latest: String = "",
        val updateAvailable: Boolean = false,
        /** Set when the update check for this plugin failed (offline, rate limit). */
        val updateError: String = "",
        /** The plugin exports signIn(): only then may the row offer 登录. */
        val canSignIn: Boolean = false
    )

    data class UiState(
        val ready: Boolean = false,
        val version: String = "",
        val sources: List<SourceInfo> = emptyList(),
        val activeSourceId: String = "",
        /** Category of the active plugin currently shown in the main pane. */
        val activeNav: NavItem? = null,
        val page: Page = Page.HOME,
        val browse: Browse? = null,
        /** Cache key of the content currently on screen, used to decide whether
         *  a background-refresh event should replace what the user is viewing.
         *  Mirrors the Go facade key: "browse|<page>" or "detail|<kind>|<id>|<offset>". */
        val contentKey: String = "",
        /** Stack of screens pushed when opening a detail/folder page. */
        val browseBackStack: List<BrowseBackEntry> = emptyList(),
        val search: SearchResult = SearchResult(),
        val query: String = "",
        val player: PlayerState = PlayerState(),
        /** Host-local collection, keyed by source. Never comes from a plugin. */
        val favorites: List<FavoriteItem> = emptyList(),
        /** True while 收藏 → 全部播放 is expanding rows into the queue. */
        val favoritePlayAllRunning: Boolean = false,
        /** True while a card's ▶ is expanding that item into the queue. */
        val browseItemPlayAllRunning: Boolean = false,
        /** True while a folder's heart is expanding its channels into favourites. */
        val folderFavoriteRunning: Boolean = false,
        /** What the player bar's heart refers to right now (song or station). */
        val currentPlayable: FavoriteItem? = null,
        val settings: AppSettings = AppSettings(),
        val message: String = "",
        // --- now playing ---
        /** The full-screen player is a page of the app, not a local flag, so a
         *  queue row or the player bar can open it on a given pane. */
        val playerOpen: Boolean = false,
        val playerPane: PlayerPane = PlayerPane.LYRICS,
        /** Minimal driving view: one title, one play button, one progress bar. */
        /** 播放界面（首页）是否最大化到 32:9 超宽。默认 16:9；离开播放页自动还原。 */
        val maximized: Boolean = false,
        val lyrics: LyricsText? = null,
        /** Track the current lyrics belong to, to drop late responses. */
        val lyricsTrackId: String = "",
        val lyricsLoading: Boolean = false,
        // --- plugin manager ---
        val origins: List<PluginOrigin> = emptyList(),
        val updates: List<PluginUpdate> = emptyList(),
        val updatesRunning: Boolean = false,
        // --- community catalogue (https://mygo-music.egoist.dev/zh/plugins/) ---
        val community: List<PluginCatalog.Item> = emptyList(),
        val communityLoading: Boolean = false,
        /** Empty on success; a readable reason when the fetch/parse failed. */
        val communityError: String = "",
        /** Page to return to, so BACK matches where 社区 was opened from. */
        val communityFrom: Page = Page.PLUGINS,
        // --- app self-update ---
        val appUpdateChecking: Boolean = false,
        val appUpdate: AppUpdateInfo? = null,
        val appUpdateDownloading: Boolean = false,
        /** Non-empty while an install or update check is in flight. */
        val busy: String = "",
        /** Plugin whose settings form is open; empty when the form is closed. */
        val settingsFor: String = "",
        val pluginSettings: List<PluginSetting> = emptyList(),
        /** Plugin awaiting an uninstall confirmation. */
        val confirmUninstall: String = "",
        // --- accounts ---
        /** Who is signed in, by plugin id. Absent means nobody. */
        val accounts: Map<String, Account> = emptyMap(),
        /** Plugin whose sign-in is in flight (the QR card is up meanwhile). */
        val signingIn: String = "",
        /** What a signing-in plugin wants shown: a QR code or a line of text. */
        val signInPrompt: SignInPrompt? = null
    ) {
        /** The rows the plugin manager renders. Derived, never stored, so a
         *  refresh of any of the three inputs cannot leave the list stale. */
        val plugins: List<PluginRow>
            get() = sources.filter { it.id != LOCAL_ID }.map { src ->
                val origin = origins.firstOrNull { it.id == src.id }
                val update = updates.firstOrNull { it.id == src.id }
                PluginRow(
                    id = src.id,
                    name = src.name.ifBlank { src.id },
                    version = origin?.version?.takeIf { it.isNotBlank() } ?: src.version,
                    repo = origin?.repo ?: "",
                    settingCount = src.settings.size,
                    latest = update?.latest ?: "",
                    updateAvailable = update?.available == true && update.latest.isNotBlank(),
                    updateError = update?.error ?: "",
                    canSignIn = src.canSignIn
                )
            }

        /** Key of whatever the player bar would favourite, including tracks
         *  started by the notification or a playlist outside the current page. */
        val currentFavoriteKey: String
            get() = currentPlayable?.key ?: run {
                val track = player.currentTrack ?: return ""
                val src = player.pluginId.ifBlank { track.source }.ifBlank { activeSourceId }
                "$src|TRACK|${track.id}"
            }
    }

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    /**
     * Go facade calls throw: a plugin can time out ("the plugin didn't answer
     * home in time"), a page id can be wrong, the m3u8 can 404. A bare
     * `viewModelScope.launch` hands that exception to the main dispatcher, which
     * kills the process — a slow radio API would take the head unit down while
     * the user is driving. Every coroutine in this class therefore runs through
     * [guarded] and reports the failure in the existing toast bubble.
     */
    private val guard = CoroutineExceptionHandler { _, t ->
        _ui.value = _ui.value.copy(
            message = t.message?.takeIf { it.isNotBlank() } ?: "操作失败",
            busy = "",
            lyricsLoading = false
        )
    }

    /** viewModelScope with [guard] attached: same Job, same lifetime. */
    private val guarded: CoroutineScope
        get() = CoroutineScope(viewModelScope.coroutineContext + guard)

    /** Local library is exposed as a source alongside installed plugins, so
     *  the driver switches to it from the same plugin dropdown. */
    private fun localSource(): SourceInfo = SourceInfo(id = LOCAL_ID, name = "本地曲库")

    /** Favourites are owned by the host, not by Go or any plugin. */
    private var favoriteStore: FavoriteStore? = null
    private var uiStateStore: UiStateStore? = null
    private var appContext: Context? = null

    /** Snapshot writes are coalesced: track/playing events burst on a seek. */
    private val sessionHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveSessionRunnable = Runnable { saveSessionNow() }

    fun init(context: Context) {
        if (_ui.value.ready) return
        appContext = context.applicationContext
        if (favoriteStore == null) favoriteStore = FavoriteStore(context.applicationContext)
        if (uiStateStore == null) uiStateStore = UiStateStore(context.applicationContext)
        val savedFavorites = favoriteStore!!.all()
        val savedUi = uiStateStore!!.load()
        guarded.launch {
            val count = GoBridge.init(context)
            GoBridge.startPlaybackService(context)
            // First screen uses whatever is already installed (including the
            // bundled plugins GoBridge unpacked from assets) so the plugin list
            // shows immediately. Seeding from GitHub — a one-time network step —
            // is deferred to a background launch below, so a slow/unavailable
            // network can never hold the UI hostage on first boot.
            val plugins = MusicRepository.sources()
            // Local library is a source of its own, not a category inside every
            // plugin. Keep it last so a real plugin stays the default.
            val sources = plugins + localSource()
            val settings = MusicRepository.appSettings()
            // Rebuild the Go queue/station before reading player state, so the
            // first frame already shows the restored track and its position.
            runCatching { MusicRepository.resumeSession(settings.autoResume) }
                .onFailure { android.util.Log.w("MyGoSession", "resumeSession failed", it) }
            val player = MusicRepository.queue()
            val firstPlugin = plugins.firstOrNull()

            // Restore where the driver was, never to a source that was removed
            // while the app was closed.
            val savedSourceId = savedUi?.sourceId?.takeIf { id ->
                id == LOCAL_ID || plugins.any { it.id == id }
            }
            val activeId = savedSourceId ?: (firstPlugin?.id ?: LOCAL_ID)
            val activeSource = sources.firstOrNull { it.id == activeId }
            val savedNav = savedUi?.navKey?.takeIf { it.isNotBlank() }
                ?.let { key -> activeSource?.navigation?.firstOrNull { it.key == key } }
            val activeNav = if (activeId == LOCAL_ID) null else savedNav ?: defaultNav(activeSource)
            val restoredPage = runCatching { savedUi?.page?.let { Page.valueOf(it) } }.getOrNull()
            val page = if (activeId == LOCAL_ID) Page.LIBRARY else (restoredPage ?: Page.HOME)
            val localBrowse = if (page == Page.LIBRARY)
                runCatching { MusicRepository.localTracks() }.getOrNull() else null
            val restoredPane = savedUi?.playerPane?.let { key ->
                runCatching { PlayerPane.valueOf(key) }.getOrNull()
            } ?: PlayerPane.LYRICS

            _ui.value = _ui.value.copy(
                ready = true,
                version = MusicRepository.version(),
                sources = sources,
                activeSourceId = activeId,
                activeNav = activeNav,
                page = page,
                browse = localBrowse,
                player = player,
                favorites = savedFavorites,
                settings = settings,
                playerOpen = savedUi?.playerOpen ?: false,
                playerPane = restoredPane,
                maximized = savedUi?.maximized ?: false,
                message = when {
                    activeId == LOCAL_ID -> "未安装插件，已显示本地曲库"
                    else -> "已加载 $count 个音源"
                }
            )
            if (activeId != LOCAL_ID) refreshBrowse()
            refreshPluginMeta()
            refreshAccounts()
            // The page enum is persisted but the catalogue is not: if the car
            // was parked on 社区 before the process died, re-fetch on boot so
            // the restored screen is not an empty list.
            if (page == Page.COMMUNITY) loadCommunity()

            // One-time GitHub seeding runs AFTER first paint. A successful
            // install emits pluginInstalled, which afterPluginListChanged()
            // picks up to refresh the list automatically. Failures only add a
            // hint; the bundled plugins keep working and a later boot retries.
            guarded.launch {
                val installFailures = ensureDefaultPlugins()
                // Refresh explicitly rather than trusting event timing: events
                // use replay=1, so a burst of pluginInstalled could overwrite
                // each other before the collector catches up.
                afterPluginListChanged()
                if (installFailures.isNotEmpty()) {
                    _ui.value = _ui.value.copy(
                        message = "已用已安装插件启动；${installFailures.joinToString("、")}安装失败，可在插件管理中重试"
                    )
                }
            }
        }
        guarded.launch {
            MusicRepository.events.collect { event -> handleEvent(event) }
        }
        // Refresh previously cached plugin content in the background at boot.
        // The Go side walks every cache entry, re-fetches it and emits
        // contentUpdated for the ones still on screen. No cache yet (first run)
        // means a no-op — the first open populates it instead.
        guarded.launch {
            try {
                facade.Facade.refreshContent()
            } catch (t: Throwable) {
                android.util.Log.w("MyGoCache", "refreshContent failed", t)
            }
        }
        consumeInstallLink()
    }

    /**
     * Seed both default plugins from their GitHub repos. Repo installs carry
     * .origin.json, so 检查更新 can keep them current; the assets copy in
     * GoBridge is only an offline first-boot fallback. Repos already installed
     * are skipped, so an offline boot neither blocks nor re-downloads anything.
     * Failures are returned for a UI hint and retried on the next boot.
     */
    private suspend fun ensureDefaultPlugins(): List<String> {
        val context = appContext ?: return emptyList()
        val prefs = context.getSharedPreferences("mygocar_default_plugins", Context.MODE_PRIVATE)
        // Seeded once: a user who later uninstalls a default plugin keeps it
        // uninstalled, and 检查更新 still handles upgrades from its repo.
        if (prefs.getBoolean(SEEDED_KEY, false)) return emptyList()
        val installedRepos = runCatching { MusicRepository.pluginOrigins() }
            .getOrDefault(emptyList())
            .map { it.repo }
            .toSet()
        val missing = DEFAULT_PLUGIN_REPOS.filter { repo ->
            installedRepos.none { it.equals(repo, ignoreCase = true) }
        }
        if (missing.isEmpty()) {
            prefs.edit().putBoolean(SEEDED_KEY, true).apply()
            return emptyList()
        }
        val failures = mutableListOf<String>()
        for (repo in missing) {
            when (PluginInstaller.installFromRepo(repo)) {
                is PluginInstaller.Result.Ok -> Unit
                is PluginInstaller.Result.Failed -> failures += repo
            }
        }
        // Only mark done when both succeeded; a later boot retries so an
        // offline first start does not permanently lose the repo installs.
        if (failures.isEmpty()) prefs.edit().putBoolean(SEEDED_KEY, true).apply()
        return failures
    }

    /** Consume a mygocar://install or mygo-music://install-plugin?repo=...
     *  link once the Go bridge is ready. Both schemes are parked by
     *  MainActivity before this ViewModel exists. */
    private fun consumeInstallLink() {
        val repo = com.andy8401.mygo.car.bridge.InstallRequest.pendingRepo ?: return
        com.andy8401.mygo.car.bridge.InstallRequest.pendingRepo = null
        guarded.launch {
            _ui.value = _ui.value.copy(message = "正在安装 $repo", page = Page.PLUGINS)
            when (val result = PluginInstaller.installFromRepo(repo)) {
                is PluginInstaller.Result.Ok -> {
                    _ui.value = _ui.value.copy(message = "已安装 ${result.id}")
                    afterPluginListChanged()
                }
                is PluginInstaller.Result.Failed ->
                    _ui.value = _ui.value.copy(message = "安装失败：${result.message}")
            }
        }
    }

    private fun handleEvent(event: String) {
        val o = runCatching { org.json.JSONObject(event) }.getOrNull()
        val type = o?.optString("event", "") ?: return
        when (type) {
            // A new track invalidates the words on screen; every other player
            // event only moves the cursor.
            "track" -> guarded.launch {
                val player = MusicRepository.queue()
                val now = player.currentTrack
                val src = player.pluginId.ifBlank { now?.source ?: "" }
                // A station's queue rows are a moving window of programmes; the
                // thing the driver favourited is the station itself, so keep it.
                val keepStation = player.stationId.isNotBlank() &&
                    _ui.value.currentPlayable?.kind == BrowseItem.Kind.STATION.name
                _ui.value = _ui.value.copy(
                    player = player,
                    currentPlayable = if (keepStation) _ui.value.currentPlayable
                        else now?.let { it.toFavorite(src) }
                )
                // MediaSession identity: the track event arrives after Go's
                // Load(), so update the cache and patch the already-loaded
                // MediaItem (title/artist/artwork) for the head unit.
                PlaybackMetadataStore.update(now)
                PlaybackMetadataStore.patchLoadedItem()
                loadLyricsFor(player)
                scheduleSessionSave()
            }
            "playing", "state" -> guarded.launch {
                _ui.value = _ui.value.copy(player = MusicRepository.queue())
                scheduleSessionSave()
            }
            "error" -> _ui.value = _ui.value.copy(message = o.optString("message", "错误"))
            "pluginInstalled", "pluginRemoved" -> guarded.launch { afterPluginListChanged() }
            // Background cache refresh finished for one entry. Replace the UI
            // only if the user is still looking at exactly that entry; a page
            // opened meanwhile keeps its cache and refreshes on next visit.
            "contentUpdated" -> {
                val pluginID = o.optString("pluginID", "")
                val kind = o.optString("kind", "")
                val key = when (kind) {
                    "browse" -> "browse|" + o.optString("page", "").ifEmpty { "home" }
                    "detail" -> {
                        val d = o.optString("detail")
                        val itemId = o.optString("id")
                        "detail|$d|$itemId|" + o.optInt("offset", 0)
                    }
                    else -> ""
                }
                if (key.isEmpty() || pluginID != _ui.value.activeSourceId) return
                if (key != _ui.value.contentKey) return
                guarded.launch {
                    if (key.startsWith("browse|")) {
                        refreshBrowse()
                    } else {
                        reloadDetailInPlace()
                    }
                }
            }
            // A plugin signing in shows either a page (host.webSignIn, handled
            // by SignInCoordinator) or a QR code, which arrives here.
            "signInPrompt" -> {
                val prompt = Json.signInPrompt(event)
                val cleared = prompt == null || (prompt.text.isBlank() && !prompt.hasQR)
                _ui.value = _ui.value.copy(signInPrompt = if (cleared) null else prompt)
            }
            "account" -> guarded.launch { refreshAccount(o.optString("plugin", "")) }
            "toast" -> _ui.value = _ui.value.copy(message = o.optString("toast", ""))
        }
    }

    /**
     * Re-read the plugin list after an install or uninstall. The active source
     * may have just been removed, in which case the shelves must be cleared
     * instead of showing a source that no longer exists.
     */
    private suspend fun afterPluginListChanged() {
        val plugins = MusicRepository.sources()
        val sources = plugins + localSource()
        val origins = runCatching { MusicRepository.pluginOrigins() }.getOrDefault(_ui.value.origins)
        val oldActive = _ui.value.activeSourceId
        val activeIsLocal = oldActive == LOCAL_ID
        val pluginStillThere = plugins.any { it.id == oldActive }
        val active = when {
            activeIsLocal -> LOCAL_ID
            pluginStillThere -> oldActive
            plugins.isNotEmpty() -> plugins.first().id
            else -> LOCAL_ID
        }
        val activeSource = sources.firstOrNull { it.id == active }
        val currentNav = _ui.value.activeNav
        val nav = if (currentNav != null && activeSource?.navigation?.any { it.key == currentNav.key } == true) {
            currentNav
        } else {
            defaultNav(activeSource)
        }
        _ui.value = _ui.value.copy(
            sources = sources,
            origins = origins,
            activeSourceId = active,
            activeNav = nav,
            // Drop update rows for plugins that are gone.
            updates = _ui.value.updates.filter { u -> plugins.any { it.id == u.id } }
        )
        if (active == LOCAL_ID) {
            val local = runCatching { MusicRepository.localTracks() }.getOrNull()
            _ui.value = _ui.value.copy(page = Page.LIBRARY, activeNav = null, browse = local)
        } else if (!pluginStillThere && !activeIsLocal) {
            _ui.value = _ui.value.copy(
                page = Page.HOME,
                browse = Browse(title = "", sections = emptyList())
            )
            refreshBrowse()
        }
        // A freshly installed source may already have an account (its own
        // session store), and an uninstalled one must not keep a stale name.
        refreshAccounts()
    }

    private suspend fun refreshPluginMeta() {
        val origins = runCatching { MusicRepository.pluginOrigins() }.getOrDefault(emptyList())
        _ui.value = _ui.value.copy(origins = origins)
    }

    // ------------------------------------------------------------- accounts

    /**
     * Reads who is signed in to one source. Only sources that export account()
     * are asked; for the rest the entry is simply absent, which the UI renders
     * as "not signed in".
     */
    private suspend fun refreshAccount(pluginId: String) {
        if (pluginId.isBlank()) return
        val source = _ui.value.sources.firstOrNull { it.id == pluginId } ?: return
        if (!source.canAccount) {
            _ui.value = _ui.value.copy(accounts = _ui.value.accounts - pluginId)
            return
        }
        val account = runCatching { MusicRepository.account(pluginId) }.getOrNull()
        val signedIn = account != null && account.signedIn && account.name.isNotBlank()
        _ui.value = _ui.value.copy(
            accounts = if (signedIn) _ui.value.accounts + (pluginId to account!!)
            else _ui.value.accounts - pluginId
        )
    }

    /** Reads the account of every source that can have one. */
    private suspend fun refreshAccounts() {
        _ui.value.sources.filter { it.canAccount }.forEach { refreshAccount(it.id) }
    }

    /**
     * Starts a source's sign-in.
     *
     * This is the entry point that did not exist: 网易云 / QQ音乐 / 喜马拉雅 only
     * ask the host for a sign-in page from inside their own signIn(), so with
     * nothing calling it the page could never appear.
     */
    fun signIn(pluginId: String) {
        if (pluginId.isBlank() || _ui.value.signingIn.isNotBlank()) return
        _ui.value = _ui.value.copy(signingIn = pluginId, message = "正在登录…")
        guarded.launch {
            val result = runCatching { MusicRepository.signIn(pluginId) }
            val account = result.getOrNull()
            val failure = result.exceptionOrNull()
            _ui.value = _ui.value.copy(
                signingIn = "",
                signInPrompt = null,
                message = when {
                    failure != null -> "登录失败：${failure.message ?: "未知错误"}"
                    account != null && account.signedIn ->
                        "已登录${account.name.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}"
                    else -> "登录未完成"
                }
            )
            refreshAccount(pluginId)
        }
    }

    fun signOut(pluginId: String) {
        if (pluginId.isBlank()) return
        guarded.launch {
            val result = runCatching { MusicRepository.signOut(pluginId) }
            _ui.value = _ui.value.copy(
                accounts = _ui.value.accounts - pluginId,
                message = result.exceptionOrNull()?.let { "退出失败：${it.message ?: "未知错误"}" }
                    ?: "已退出登录"
            )
            refreshAccount(pluginId)
        }
    }

    /** Closes the QR card without cancelling the sign-in the plugin is waiting on. */
    fun dismissSignInPrompt() {
        _ui.value = _ui.value.copy(signInPrompt = null)
    }

    /** Default category is the plugin's built-in home, or its first declared item. */
    private fun defaultNav(source: SourceInfo?): NavItem? =
        source?.navigation?.firstOrNull { it.builtin == "home" }
            ?: source?.navigation?.firstOrNull()

    /**
     * Go facade maps an empty page (and "home") to a plugin's Home(). Builtin
     * categories are app-level concepts, so plugin page ids differ: cnradio's
     * builtin "stations" is Browse("all"), while another source may answer
     * Browse("stations"). Try the known ids in order and fall back to Home.
     */
    private fun navPageCandidates(item: NavItem?): List<String> = when {
        item == null || item.builtin == "home" -> listOf("")
        item.builtin == "stations" -> listOf("all", "stations", "")
        item.builtin.isNotBlank() -> listOf(item.builtin, "")
        item.page.isNotBlank() -> listOf(item.page)
        else -> listOf("")
    }

    suspend fun refreshBrowse() {
        val id = _ui.value.activeSourceId
        val nav = _ui.value.activeNav
        val expectedKey = nav?.key
        if (id.isBlank()) return
        // 收藏 is a host-side category: never sent to the plugin's browse().
        if (nav?.builtin == FAVORITES_NAV_ID) {
            if (id == _ui.value.activeSourceId) {
                _ui.value = _ui.value.copy(browse = favoritesBrowse(id))
            }
            return
        }
        if (id == LOCAL_ID) {
            val local = try {
                MusicRepository.localTracks()
            } catch (e: Exception) {
                if (id == _ui.value.activeSourceId) {
                    _ui.value = _ui.value.copy(
                        browse = Browse(title = "", sections = emptyList()),
                        message = "本地曲库加载失败：${e.message ?: "未知错误"}"
                    )
                }
                return
            }
            if (id == _ui.value.activeSourceId) _ui.value = _ui.value.copy(browse = local)
            return
        }
        val browse = try {
            var result: Browse? = null
            var resultKey = ""
            var lastFailure: Exception? = null
            for (page in navPageCandidates(nav)) {
                try {
                    result = MusicRepository.browse(id, page)
                    // Go normalizes "" to "home" when building the cache key.
                    resultKey = "browse|" + page.ifEmpty { "home" }
                    break
                } catch (e: Exception) {
                    lastFailure = e
                }
            }
            if (result == null) throw (lastFailure ?: IllegalStateException("没有可打开的页面"))
            // Carry the key alongside the result; only commit both after the
            // staleness check below so a switched-away page sets neither.
            result to resultKey
        } catch (e: Exception) {
            // A source that times out must not leave the page on "加载中…"
            // forever, and must not escape to the guard as a bare toast either:
            // the user needs both the empty state and the reason.
            if (id == _ui.value.activeSourceId && expectedKey == _ui.value.activeNav?.key) {
                _ui.value = _ui.value.copy(
                    browse = Browse(title = "", sections = emptyList()),
                    message = "加载失败：${e.message ?: "未知错误"}"
                )
            }
            return
        }
        // A network source can answer after the user has already switched plugin
        // or category; dropping the late result keeps the header and content in step.
        if (id != _ui.value.activeSourceId || expectedKey != _ui.value.activeNav?.key) return
        _ui.value = _ui.value.copy(browse = browse.first, contentKey = browse.second)
    }

    fun selectSource(id: String) {
        if (id == _ui.value.activeSourceId) return
        val source = _ui.value.sources.firstOrNull { it.id == id }
        if (id == LOCAL_ID) {
            _ui.value = _ui.value.copy(
                activeSourceId = id,
                activeNav = null,
                page = Page.LIBRARY,
                query = "",
                browse = Browse(title = "", sections = emptyList())
            )
            guarded.launch { refreshBrowse() }
            persistUi()
            return
        }
        _ui.value = _ui.value.copy(
            activeSourceId = id,
            activeNav = defaultNav(source),
            page = Page.HOME,
            query = "",
            // Clear the old source's shelves instead of showing them under the
            // new source's title while the new page loads.
            browse = Browse(title = "", sections = emptyList())
        )
        guarded.launch { refreshBrowse() }
        persistUi()
    }

    /** Select a category declared by the active plugin's navigation array. */
    fun selectNav(item: NavItem) {
        val id = _ui.value.activeSourceId
        if (id.isBlank()) return
        _ui.value = _ui.value.copy(
            activeNav = item,
            page = Page.HOME,
            query = "",
            browse = Browse(title = item.label, sections = emptyList()),
            browseBackStack = emptyList()
        )
        guarded.launch { refreshBrowse() }
        persistUi()
    }

    // ---------------------------------------------------------------- favourites

    /** Build the contents of a source's 收藏 category entirely from local rows. */
    private fun favoritesBrowse(sourceId: String): Browse {
        val rows = _ui.value.favorites.filter { it.sourceId == sourceId }
        return Browse(
            title = "收藏",
            subtitle = "仅保存在本机 · 共 ${rows.size} 项",
            sections = if (rows.isEmpty()) emptyList()
            else listOf(Section("我的收藏", rows.map { it.toBrowseItem() }))
        )
    }

    /** Select the fixed 收藏 category appended to every source's navigation. */
    fun selectFavoriteNav() {
        val source = _ui.value.activeSourceId
        if (source.isBlank()) return
        _ui.value = _ui.value.copy(
            activeNav = NavItem(builtin = FAVORITES_NAV_ID, name = "收藏", icon = "favorite"),
            page = Page.HOME,
            query = "",
            browse = favoritesBrowse(source),
            browseBackStack = emptyList()
        )
        persistUi()
    }

    fun isFavorite(key: String): Boolean =
        key.isNotBlank() && _ui.value.favorites.any { it.key == key }

    /** Save or remove one row. No plugin is contacted; only local storage changes. */
    fun toggleFavorite(item: FavoriteItem) {
        val store = favoriteStore ?: return
        if (item.itemId.isBlank() || item.title.isBlank()) return
        val added = store.toggle(item)
        val next = _ui.value.copy(
            favorites = store.all(),
            message = if (added) "已收藏「${item.title}」" else "已取消收藏"
        )
        // Standing on the 收藏 page? Rebuild it so a removed row vanishes at once.
        _ui.value = if (next.activeNav?.builtin == FAVORITES_NAV_ID) {
            next.copy(browse = favoritesBrowse(next.activeSourceId))
        } else next
    }

    /**
     * A folder card (region:/cat:) favourites the CHANNELS inside it, never the
     * folder row itself — a folder is just a page jump and is useless saved.
     *
     *  - First tap: expand the folder page, save its stations with a `folder`
     *    tag (addIfAbsent so an already-saved station is not lost).
     *  - Second tap: drop every row carrying that folder tag.
     *
     * A region page lists local stations first and then "National stations
     * (available everywhere)" as a second section. Favouriting a region saves
     * ONLY its own local section — national channels would otherwise be saved
     * 30+ times, once per region. A category (cat:) page has one section and
     * is taken whole.
     *
     * Both the tag and the toggle are host-side; the plugin is read-only here.
     */
    fun toggleFavoriteFolder(item: BrowseItem) {
        val store = favoriteStore ?: return
        val source = _ui.value.activeSourceId
        val page = item.id
        if (source.isBlank() || page.isBlank()) return
        if (_ui.value.folderFavoriteRunning) return

        val alreadySaved = store.byFolder(source, page).isNotEmpty()
        if (alreadySaved) {
            val removed = store.removeByFolder(source, page)
            _ui.value = _ui.value.copy(
                favorites = store.all(),
                message = "已取消收藏「${item.title}」的 $removed 个频道"
            )
            return
        }

        _ui.value = _ui.value.copy(folderFavoriteRunning = true)
        guarded.launch {
            val sections = runCatching { MusicRepository.browse(source, page) }
                .getOrNull()?.sections.orEmpty()
            // region:<code> → first section only (the region's own stations);
            // skip the trailing national section. cat:<id> → every section.
            val wanted = if (page.startsWith("region:")) sections.take(1) else sections
            val stations = wanted.flatMap { it.items }
                .filter { it.kind == BrowseItem.Kind.STATION && it.id.isNotBlank() }
            // Defensive dedupe within the chosen sections.
            val unique = LinkedHashMap<String, BrowseItem>()
            stations.forEach { unique.putIfAbsent(it.id, it) }
            val rows = unique.values.map { it.toFavorite(source).copy(folder = page) }
            // Migrate an older build's saved-folder row: the channels replace it.
            store.removeLinkRow(source, page)
            val added = store.addIfAbsent(rows)
            _ui.value = _ui.value.copy(
                favorites = store.all(),
                folderFavoriteRunning = false,
                message = if (added > 0) "已收藏「${item.title}」内的 $added 个频道"
                          else "「${item.title}」里的频道都已收藏"
            )
        }
    }

    /** The player bar's heart: favourites whatever is actually playing. */
    fun toggleCurrentFavorite() {
        val item = _ui.value.currentPlayable ?: run {
            val track = _ui.value.player.currentTrack
            if (track == null) {
                _ui.value = _ui.value.copy(message = "当前没有可收藏的内容")
                return
            }
            val src = _ui.value.player.pluginId.ifBlank { track.source }.ifBlank { _ui.value.activeSourceId }
            track.toFavorite(src)
        }
        toggleFavorite(item)
    }

    fun navigate(page: Page) {
        // 最大化只属于播放界面（首页）；切走时还原为 16:9。
        _ui.value = _ui.value.copy(
            page = page,
            maximized = if (page == Page.HOME) _ui.value.maximized else false,
            browseBackStack = emptyList()
        )
        guarded.launch {
            when (page) {
                Page.LIBRARY -> _ui.value = _ui.value.copy(browse = MusicRepository.localTracks())
                Page.SETTINGS -> _ui.value = _ui.value.copy(settings = MusicRepository.appSettings())
                Page.PLUGINS -> refreshPluginMeta()
                Page.HOME -> refreshBrowse()
                Page.COMMUNITY -> Unit // loadCommunity() is called by openCommunity()
                else -> Unit
            }
        }
        persistUi()
    }

    /** Open the community catalogue. [from] is remembered so BACK returns to
     *  whichever of 插件管理 / 设置 opened it. */
    fun openCommunity(from: Page = Page.PLUGINS) {
        _ui.value = _ui.value.copy(
            page = Page.COMMUNITY,
            communityFrom = from,
            communityError = "",
            maximized = false,
            browseBackStack = emptyList()
        )
        loadCommunity()
        persistUi()
    }

    /** Fetch and parse the upstream plugin page. Failures keep the last good
     *  list on screen and show a retry hint instead of blanking the page. */
    fun loadCommunity() = guarded.launch {
        if (_ui.value.communityLoading) return@launch
        _ui.value = _ui.value.copy(communityLoading = true, communityError = "")
        val result = PluginCatalog.load()
        _ui.value = _ui.value.copy(
            communityLoading = false,
            community = result.getOrDefault(_ui.value.community),
            communityError = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                ?: if (result.isFailure) "无法加载插件社区" else ""
        )
    }

    /**
     * BACK from a detail/folder page: pop one snapshot and restore it. Nested
     * folders push one entry each, so this steps back one level at a time until
     * the stack is empty, which means the original category home.
     */
    fun navigateBack() {
        val stack = _ui.value.browseBackStack
        if (stack.isEmpty()) {
            navigate(Page.HOME)
            return
        }
        val prev = stack.last()
        _ui.value = _ui.value.copy(
            page = prev.page,
            browse = prev.browse,
            activeNav = prev.activeNav,
            browseBackStack = stack.dropLast(1)
        )
    }

    // ---------------------------------------------------------------- browsing

    fun openBrowsePage(pageId: String) {
        // A show page's "load more" row hands back "show:<id>:<offset>", which is
        // a detail request, not a Browse page. Sending it to browse() would make
        // the plugin answer "没有这个喜马拉雅页面".
        parseDetailPage(pageId)?.let { (kind, id, offset) ->
            openDetail(kind, id, offset)
            return
        }
        val id = _ui.value.activeSourceId
        guarded.launch {
            // A bad page id must not kill the process: Go throws across JNI.
            runCatching { MusicRepository.browse(id, pageId) }
                .onSuccess { browse ->
                    if (id != _ui.value.activeSourceId) return@onSuccess
                    val cur = _ui.value
                    _ui.value = cur.copy(
                        browse = browse,
                        page = Page.BROWSE,
                        browseBackStack = cur.browseBackStack + BrowseBackEntry(cur.page, cur.browse, cur.activeNav)
                    )
                }
                .onFailure { e -> _ui.value = _ui.value.copy(message = "打开页面失败：${e.message ?: "未知错误"}") }
        }
    }

    /**
     * Open a plugin's detail page (show / album / artist / playlist).
     *
     * These ids are NOT Browse page ids. Upstream exports Show/Album/Artist/
     * Playlist separately, and ximalaya-web's browse() only serves its own
     * fixed pages, so routing a bare show id through browse() is exactly the
     * bug that made every 喜马拉雅 card tap fail.
     */
    fun openDetail(kind: String, id: String, offset: Int = 0) {
        val source = _ui.value.activeSourceId
        if (source.isBlank() || id.isBlank()) return
        guarded.launch {
            runCatching { MusicRepository.detail(source, kind, id, offset) }
                .onSuccess { browse ->
                    if (source != _ui.value.activeSourceId) return@onSuccess
                    val cur = _ui.value
                    val key = "detail|$kind|$id|$offset"
                    _ui.value = cur.copy(
                        browse = browse,
                        page = Page.BROWSE,
                        contentKey = key,
                        browseBackStack = cur.browseBackStack + BrowseBackEntry(cur.page, cur.browse, cur.activeNav)
                    )
                }
                .onFailure { e ->
                    _ui.value = _ui.value.copy(message = "打开详情失败：${e.message ?: "未知错误"}")
                }
        }
    }

    /**
     * Refresh the detail page currently on screen after its cached entry was
     * replaced in the background. Reuses the openDetail arguments but updates
     * only [browse] — no back-stack push, no page switch, no jump.
     */
    private suspend fun reloadDetailInPlace() {
        val source = _ui.value.activeSourceId
        val key = _ui.value.contentKey
        if (source.isBlank() || !key.startsWith("detail|")) return
        val parts = key.split("|")
        if (parts.size != 4) return
        val kind = parts[1]
        val id = parts[2]
        val offset = parts[3].toIntOrNull() ?: return
        runCatching { MusicRepository.detail(source, kind, id, offset) }
            .onSuccess { browse ->
                if (source == _ui.value.activeSourceId && key == _ui.value.contentKey) {
                    _ui.value = _ui.value.copy(browse = browse)
                }
            }
            .onFailure { /* keep the cached copy on screen */ }
    }

    /** "show:73103039:30" -> (show, 73103039, 30). Anything else is null. */
    private fun parseDetailPage(pageId: String): Triple<String, String, Int>? {
        val parts = pageId.split(":")
        if (parts.size != 3) return null
        if (parts[0] !in DETAIL_KINDS) return null
        if (parts[1].isBlank()) return null
        val offset = parts[2].toIntOrNull() ?: return null
        return Triple(parts[0], parts[1], offset)
    }

    private fun detailKind(kind: BrowseItem.Kind): String? = when (kind) {
        BrowseItem.Kind.SHOW -> "show"
        BrowseItem.Kind.ALBUM -> "album"
        BrowseItem.Kind.ARTIST -> "artist"
        BrowseItem.Kind.PLAYLIST -> "playlist"
        else -> null
    }

    private var searchJob: Job? = null

    fun search(query: String) {
        _ui.value = _ui.value.copy(query = query, page = Page.SEARCH)
        searchJob?.cancel()
        if (query.isBlank()) {
            _ui.value = _ui.value.copy(search = SearchResult())
            return
        }
        searchJob = guarded.launch {
            // A search is two or three plugin calls (tracks + 专辑), so typing
            // must not fire one per keystroke.
            delay(300)
            val result = MusicRepository.search(_ui.value.activeSourceId, query)
            if (_ui.value.query == query) _ui.value = _ui.value.copy(search = result)
        }
    }

    /** Play a Browse item. Tracks play; stations start live; other kinds open their page. */
    fun playItem(item: BrowseItem) {
        val detail = detailKind(item.kind)
        val source = _ui.value.activeSourceId
        when {
            item.kind == BrowseItem.Kind.TRACK && item.track != null ->
                playTrack(item.track, favoriteSource = source)
            item.kind == BrowseItem.Kind.STATION && item.id.isNotBlank() ->
                playStation(item, favoriteSource = source)
            detail != null && item.id.isNotBlank() -> openDetail(detail, item.id)
            // A Link carries the page it points at ("rank", "categories",
            // "search:kw"); an empty id is a description with nowhere to go.
            item.kind == BrowseItem.Kind.LINK && item.id.isNotBlank() -> openBrowsePage(item.morePage.ifBlank { item.id })
            item.id.isNotBlank() -> openBrowsePage(item.id)
        }
    }

    /**
     * cnradio's station tiles carry ids like live:<broadcast>, which are not
     * Browse page ids. They must go through StationNext, not Browse.
     */
    private fun playStation(item: BrowseItem, favoriteSource: String = "") {
        val source = favoriteSource.ifBlank { _ui.value.activeSourceId }
        _ui.value = _ui.value.copy(currentPlayable = item.toFavorite(source))
        guarded.launch {
            runCatching { MusicRepository.playStation(source, item.id) }
                .onSuccess {
                    _ui.value = _ui.value.copy(
                        player = MusicRepository.queue(),
                        message = "正在播放 ${item.title}"
                    )
                }
                .onFailure { e ->
                    _ui.value = _ui.value.copy(message = "直播启动失败：${e.message ?: "未知错误"}")
                }
        }
    }

    fun playTrack(track: Track, queue: List<Track> = listOf(track), favoriteSource: String = "") {
        val source = track.source.ifBlank { _ui.value.activeSourceId }
        _ui.value = _ui.value.copy(currentPlayable = track.toFavorite(favoriteSource.ifBlank { source }))
        guarded.launch {
            val start = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            MusicRepository.play(source, queue, start)
            _ui.value = _ui.value.copy(player = MusicRepository.queue(), message = "正在播放 ${track.name}")
        }
    }

    fun playAll(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        playTrack(tracks.first(), tracks)
    }

    /**
     * 收藏 → 全部播放. Expands every saved row of the current source into a
     * static queue, then starts from the first. Favourites are per-source, so
     * a radio source yields only stations and a music source only songs — no
     * mixed queue and no grouping logic needed.
     *
     *  - TRACK rows carry their full Track payload: straight into the queue.
     *  - STATION rows become a Track whose id is the saved "live:<id>" /
     *    "xm:<id>"; cnradio's stream() resolves that id to a fresh live URL on
     *    every open, and PlayQueueJSON clears queueStationID so next()/prev()
     *    walk the queue by index — i.e. jump between the saved stations.
     *  - PLAYLIST / SHOW / ALBUM / ARTIST rows are expanded via detail() (first
     *    page, same depth a tap reaches).
     *  - LINK rows are skipped: they are page jumps, not playable.
     *
     * Runs on [guarded] so slow detail() calls never block the UI; the
     * [UiState.favoritePlayAllRunning] flag stops a second tap mid-expand.
     */
    fun playFavoriteAll() {
        if (_ui.value.favoritePlayAllRunning) return
        val source = _ui.value.activeSourceId
        if (source.isBlank()) return
        val rows = favoriteStore?.bySource(source).orEmpty()
        if (rows.isEmpty()) {
            _ui.value = _ui.value.copy(message = "收藏夹还是空的，先收藏一些内容吧")
            return
        }
        _ui.value = _ui.value.copy(favoritePlayAllRunning = true, message = "正在展开收藏…")
        guarded.launch {
            // LinkedHashMap keeps the favourites' newest-first order and drops
            // duplicates by track id (stations expanded more than once, etc.).
            val tracks = LinkedHashMap<String, Track>()
            var skipped = 0
            for (row in rows) {
                when (row.kind) {
                    BrowseItem.Kind.TRACK.name -> {
                        row.toBrowseItem().track?.let { t ->
                            if (t.id.isNotBlank()) tracks.putIfAbsent(t.id, t)
                        } ?: skipped++
                    }
                    BrowseItem.Kind.STATION.name -> {
                        // A saved station id is already the public id stream()
                        // understands. Wrapping it as a Track makes it a normal
                        // queue row; no queueStationID means next/prev just
                        // move to the next saved station.
                        val t = Track(
                            id = row.itemId,
                            name = row.title.ifBlank { row.itemId },
                            imageUrl = row.imageUrl,
                            source = source
                        )
                        tracks.putIfAbsent(t.id, t)
                    }
                    "PLAYLIST", "SHOW", "ALBUM", "ARTIST" -> {
                        val detail = runCatching {
                            MusicRepository.detail(source, row.kind.lowercase(), row.itemId, 0)
                        }.getOrNull()
                        val found = detail?.sections?.flatMap { it.items }.orEmpty().mapNotNull { it.track }
                        if (found.isEmpty()) {
                            skipped++
                        } else {
                            found.forEach { t -> if (t.id.isNotBlank()) tracks.putIfAbsent(t.id, t) }
                        }
                    }
                    else -> skipped++ // LINK and unknown kinds are page jumps
                }
            }
            val list = tracks.values.toList()
            if (list.isEmpty()) {
                _ui.value = _ui.value.copy(
                    favoritePlayAllRunning = false,
                    message = "收藏里没有可直接播放的内容"
                )
                return@launch
            }
            // Build the queue here rather than calling playAll(): playAll fires
            // its own coroutine whose "正在播放" toast would race with the
            // summary below. PlayQueueJSON clears queueStationID, which is what
            // makes next/prev walk these rows instead of refreshing one station.
            val first = list.first()
            _ui.value = _ui.value.copy(currentPlayable = first.toFavorite(source))
            runCatching { MusicRepository.play(source, list, 0) }
                .onSuccess {
                    val suffix = if (skipped > 0) "，跳过 $skipped 项" else ""
                    _ui.value = _ui.value.copy(
                        player = MusicRepository.queue(),
                        favoritePlayAllRunning = false,
                        message = "已添加 ${list.size} 项到播放队列$suffix"
                    )
                }
                .onFailure { e ->
                    _ui.value = _ui.value.copy(
                        favoritePlayAllRunning = false,
                        message = "播放收藏失败：${e.message ?: "未知错误"}"
                    )
                }
        }
    }

    /**
     * The card ▶ the desktop build puts on album covers. Replaces the queue
     * with everything behind one tile, so a 喜马拉雅 专辑 card starts all of its
     * episodes instead of only opening the detail page.
     *
     * Shares [playFavoriteAll]'s replacement semantics: rows go through
     * [MusicRepository.play], which clears the live-station window so next/prev
     * walk this static queue. [UiState.browseItemPlayAllRunning] blocks a
     * second tap while a detail page is being expanded.
     */
    fun playBrowseItemAll(item: BrowseItem) {
        if (_ui.value.browseItemPlayAllRunning) return
        val source = _ui.value.activeSourceId
        if (source.isBlank()) return
        // LINK rows are page jumps; a blank id has no detail to expand.
        if (item.id.isBlank() || item.kind == BrowseItem.Kind.LINK) {
            _ui.value = _ui.value.copy(message = "这个卡片没有可直接播放的内容")
            return
        }
        _ui.value = _ui.value.copy(
            browseItemPlayAllRunning = true,
            message = "正在展开「${item.title}」…"
        )
        guarded.launch {
            val tracks = LinkedHashMap<String, Track>()
            when (item.kind) {
                BrowseItem.Kind.TRACK -> {
                    item.track?.takeIf { it.id.isNotBlank() }?.let { tracks.putIfAbsent(it.id, it) }
                }
                BrowseItem.Kind.STATION -> {
                    // cnradio's stream() resolves this id to a fresh live URL
                    // on every open; wrapping it keeps next/prev on the queue.
                    val t = Track(
                        id = item.id,
                        name = item.title.ifBlank { item.id },
                        imageUrl = item.imageUrl,
                        source = source
                    )
                    tracks.putIfAbsent(t.id, t)
                }
                else -> {
                    // PLAYLIST / SHOW / ALBUM / ARTIST: one detail() call, the
                    // same depth a normal card tap reaches. A plugin that
                    // cannot expand simply yields no rows and gets a toast.
                    val detail = runCatching {
                        MusicRepository.detail(source, item.kind.name.lowercase(), item.id, 0)
                    }.getOrNull()
                    detail?.sections?.flatMap { it.items }.orEmpty()
                        .mapNotNull { it.track }
                        .forEach { t -> if (t.id.isNotBlank()) tracks.putIfAbsent(t.id, t) }
                }
            }
            val list = tracks.values.toList()
            if (list.isEmpty()) {
                _ui.value = _ui.value.copy(
                    browseItemPlayAllRunning = false,
                    message = "「${item.title}」里没有可直接播放的内容"
                )
                return@launch
            }
            val first = list.first()
            _ui.value = _ui.value.copy(currentPlayable = first.toFavorite(source))
            runCatching { MusicRepository.play(source, list, 0) }
                .onSuccess {
                    _ui.value = _ui.value.copy(
                        player = MusicRepository.queue(),
                        browseItemPlayAllRunning = false,
                        message = "已播放「${item.title}」· 共 ${list.size} 项"
                    )
                }
                .onFailure { e ->
                    _ui.value = _ui.value.copy(
                        browseItemPlayAllRunning = false,
                        message = "播放失败：${e.message ?: "未知错误"}"
                    )
                }
        }
    }

    fun togglePlay() = guarded.launch {
        MusicRepository.togglePlay()
        _ui.value = _ui.value.copy(player = MusicRepository.queue())
    }

    fun next() = guarded.launch {
        runCatching { MusicRepository.next() }
        _ui.value = _ui.value.copy(player = MusicRepository.queue())
    }

    fun prev() = guarded.launch {
        runCatching { MusicRepository.prev() }
        _ui.value = _ui.value.copy(player = MusicRepository.queue())
    }

    /** Shuffle keeps the current track; only the play order changes. */
    fun toggleShuffle() = guarded.launch {
        val current = MusicRepository.queue()
        runCatching { MusicRepository.setShuffle(!current.shuffle) }
            .onFailure { android.util.Log.w("MyGoPlayMode", "setShuffle failed", it) }
        _ui.value = _ui.value.copy(player = MusicRepository.queue())
    }

    /** Cycles 不循环 -> 清单循环 -> 单曲循环 -> 不循环. */
    fun cycleRepeat() = guarded.launch {
        runCatching { MusicRepository.cycleRepeat() }
            .onFailure { android.util.Log.w("MyGoPlayMode", "cycleRepeat failed", it) }
        _ui.value = _ui.value.copy(player = MusicRepository.queue())
    }

    fun volume(v: Double) = guarded.launch { MusicRepository.volume(v) }

    fun seekTo(ms: Long) = guarded.launch {
        runCatching { MusicRepository.seek(ms) }
        scheduleSessionSave()
    }

    /** Coalesce snapshot writes: a seek fires several player events at once. */
    private fun scheduleSessionSave() {
        sessionHandler.removeCallbacks(saveSessionRunnable)
        sessionHandler.postDelayed(saveSessionRunnable, 400)
    }

    private fun saveSessionNow() {
        val position = runCatching { PlaybackHolder.current()?.currentPosition ?: 0L }.getOrDefault(0L)
        try {
            facade.Facade.saveSession(position)
        } catch (t: Throwable) {
            android.util.Log.w("MyGoSession", "saveSession failed", t)
        }
    }

    /** Skip before first paint so an empty snapshot cannot overwrite a good one. */
    private fun persistUi() {
        val ui = _ui.value
        if (!ui.ready) return
        uiStateStore?.save(
            UiStateStore.Snapshot(
                sourceId = ui.activeSourceId,
                page = ui.page.name,
                navKey = ui.activeNav?.key ?: "",
                playerOpen = ui.playerOpen,
                playerPane = ui.playerPane.name,
                maximized = ui.maximized
            )
        )
    }

    /** MainActivity.onStop: flush both layers synchronously before the process dies. */
    fun persistNow() {
        sessionHandler.removeCallbacks(saveSessionRunnable)
        saveSessionNow()
        persistUi()
    }

    fun setAutoResume(on: Boolean) = guarded.launch {
        runCatching { MusicRepository.setAppSettings(autoResume = on) }
        _ui.value = _ui.value.copy(settings = MusicRepository.appSettings())
    }

    // ------------------------------------------------------- now playing

    /**
     * Open the full-screen player. Without an explicit pane it picks lyrics
     * when the user has them enabled, so the default tap on the player bar
     * lands on the words.
     */
    fun openPlayer(pane: PlayerPane? = null) {
        val wanted = pane ?: if (_ui.value.settings.lyrics) PlayerPane.LYRICS else PlayerPane.QUEUE
        _ui.value = _ui.value.copy(playerOpen = true, playerPane = wanted)
        if (wanted == PlayerPane.LYRICS) guarded.launch { loadLyricsFor(_ui.value.player) }
        persistUi()
    }

    fun closePlayer() {
        _ui.value = _ui.value.copy(playerOpen = false)
        persistUi()
    }

    /** 播放界面的 16:9 ↔ 32:9 最大化切换；仅首页可用。 */
    fun toggleMaximized() {
        if (_ui.value.page != Page.HOME) return
        _ui.value = _ui.value.copy(maximized = !_ui.value.maximized)
        persistUi()
    }

    fun setPlayerPane(pane: PlayerPane) {
        _ui.value = _ui.value.copy(playerPane = pane)
        if (pane == PlayerPane.LYRICS) guarded.launch { loadLyricsFor(_ui.value.player) }
        persistUi()
    }

    /** Tap a queue row: jump the cursor there instead of rebuilding the queue. */
    fun playAt(index: Int) = guarded.launch {
        runCatching { MusicRepository.playAt(index) }
            .onSuccess {
                val player = MusicRepository.queue()
                val now = player.currentTrack
                val src = player.pluginId.ifBlank { now?.source ?: "" }
                _ui.value = _ui.value.copy(
                    player = player,
                    currentPlayable = now?.let { it.toFavorite(src) },
                    message = "切换到第 ${index + 1} 首"
                )
                loadLyricsFor(player)
            }
            .onFailure { e ->
                // A live station's rows are a rolling window, not a queue.
                _ui.value = _ui.value.copy(message = "切换失败：${e.message ?: "未知错误"}")
            }
    }

    fun setLyricsEnabled(on: Boolean) = guarded.launch {
        MusicRepository.setAppSettings(lyrics = on)
        _ui.value = _ui.value.copy(
            settings = _ui.value.settings.copy(lyrics = on),
            // Hiding the pane the user is standing on would leave an empty
            // screen, so fall through to the queue.
            playerPane = if (!on && _ui.value.playerPane == PlayerPane.LYRICS) PlayerPane.QUEUE else _ui.value.playerPane,
            message = if (on) "已显示歌词" else "已隐藏歌词"
        )
        if (on) loadLyricsFor(_ui.value.player)
    }

    /**
     * Fetch lyrics for the track in [player], unless they are already loaded.
     * A source without lyrics answers with supported=false plus a reason, which
     * is shown in the pane — never an error dialog.
     */
    private suspend fun loadLyricsFor(player: PlayerState, force: Boolean = false) {
        if (!_ui.value.settings.lyrics && !force) return
        val track = player.currentTrack
        if (track == null || track.id.isBlank()) return
        if (!force && track.id == _ui.value.lyricsTrackId && _ui.value.lyrics != null) return
        // music.Info.id is the plugin's own id; a track also carries its source.
        val plugin = player.pluginId.ifBlank { track.source }
        if (plugin.isBlank()) return

        _ui.value = _ui.value.copy(lyricsTrackId = track.id, lyricsLoading = true)
        val result = runCatching { MusicRepository.lyrics(plugin, track.id) }
        // The user may have skipped on while this was in flight.
        if (track.id != _ui.value.lyricsTrackId) return
        _ui.value = _ui.value.copy(
            lyricsLoading = false,
            lyrics = result.getOrElse { e ->
                LyricsText(reason = "歌词加载失败：${e.message ?: "未知错误"}")
            }
        )
    }

    fun setQuality(q: String) = guarded.launch {
        MusicRepository.setAppSettings(quality = q)
        val label = when (q) {
            "low" -> "标准"
            "high" -> "高品质"
            "lossless" -> "无损"
            else -> q
        }
        _ui.value = _ui.value.copy(settings = _ui.value.settings.copy(quality = q), message = "音质设为 $label")
    }

    fun dismissMessage() { _ui.value = _ui.value.copy(message = "") }

    // ---------------------------------------------------- plugin management

    /** Install from a SAF-picked zip. The file is copied to private storage
     *  first because the Go process cannot open a content:// Uri. */
    fun installFromUri(context: Context, uri: Uri) = guarded.launch {
        _ui.value = _ui.value.copy(busy = "正在安装所选文件…")
        when (val result = PluginInstaller.installFromSaf(context, uri)) {
            is PluginInstaller.Result.Ok -> {
                _ui.value = _ui.value.copy(busy = "", message = "已安装 ${result.id}")
                afterPluginListChanged()
            }
            is PluginInstaller.Result.Failed ->
                _ui.value = _ui.value.copy(busy = "", message = "安装失败：${result.message}")
        }
    }

    /** Install or update from a GitHub owner/repo. Network runs inside Go. */
    fun installFromRepo(repo: String) = guarded.launch {
        val target = repo.trim()
        if (target.isBlank()) {
            _ui.value = _ui.value.copy(message = "请输入 owner/repo")
            return@launch
        }
        if (_ui.value.busy.isNotBlank()) return@launch
        _ui.value = _ui.value.copy(busy = "正在从 $target 安装…")
        when (val result = PluginInstaller.installFromRepo(target)) {
            is PluginInstaller.Result.Ok -> {
                _ui.value = _ui.value.copy(busy = "", message = "已安装/更新 ${result.id}")
                afterPluginListChanged()
            }
            is PluginInstaller.Result.Failed ->
                _ui.value = _ui.value.copy(busy = "", message = "安装失败：${result.message}")
        }
    }

    fun checkUpdates() = guarded.launch {
        if (_ui.value.updatesRunning) return@launch
        _ui.value = _ui.value.copy(updatesRunning = true, busy = "正在检查更新…")
        val result = runCatching { MusicRepository.pluginUpdates() }
        val updates = result.getOrDefault(emptyList())
        val failure = result.exceptionOrNull()
        _ui.value = _ui.value.copy(
            updatesRunning = false,
            busy = "",
            updates = updates,
            message = when {
                failure != null -> "检查更新失败：${failure.message ?: "网络错误"}"
                updates.none { it.repo.isNotBlank() } -> "没有来自仓库的插件，无需检查"
                updates.any { it.error.isNotBlank() } -> "部分插件检查失败：${updates.first { it.error.isNotBlank() }.error}"
                else -> "检查完成：${updates.count { it.available }} 个可更新"
            }
        )
    }

    /** Check the release repository (BuildVersion.ReleaseRepo) for a newer car APK. */
    fun checkAppUpdate() = guarded.launch {
        if (_ui.value.appUpdateChecking) return@launch
        _ui.value = _ui.value.copy(appUpdateChecking = true)
        val result = AppUpdater.check(BuildVersion.ReleaseRepo)
        val release = result.getOrNull()
        val failure = result.exceptionOrNull()
        _ui.value = _ui.value.copy(
            appUpdateChecking = false,
            appUpdate = when {
                release != null && release.apkUrl.isNotBlank() &&
                    AppUpdater.isNewer(release.version, BuildVersion.Name) -> AppUpdateInfo(
                    version = release.version,
                    notes = release.notes,
                    downloadUrl = release.apkUrl,
                    pageUrl = release.pageUrl,
                    assetName = release.apkName
                )
                else -> null
            },
            message = when {
                failure != null -> "检查更新失败：${failure.message ?: "网络错误"}"
                release == null -> "更新源 ${BuildVersion.ReleaseRepo} 尚未发布版本"
                release.apkUrl.isBlank() -> "发现新版本 ${release.version}，但未附带 APK"
                !AppUpdater.isNewer(release.version, BuildVersion.Name) ->
                    "已是最新版本（${BuildVersion.Name}）"
                else -> ""
            }
        )
    }

    fun dismissAppUpdate() {
        _ui.value = _ui.value.copy(appUpdate = null)
    }

    /** Download the selected APK and hand it to the system installer. */
    fun downloadAndInstallAppUpdate() = guarded.launch {
        val info = _ui.value.appUpdate ?: return@launch
        val context = appContext ?: run {
            _ui.value = _ui.value.copy(message = "无法安装：缺少应用上下文")
            return@launch
        }
        _ui.value = _ui.value.copy(
            appUpdate = null,
            appUpdateDownloading = true,
            message = "正在下载 ${info.version}…"
        )
        val result = runCatching { AppUpdater.download(context, info.downloadUrl) }
        val file = result.getOrNull()
        val failure = result.exceptionOrNull()
        val message = when {
            failure != null -> "下载失败：${failure.message ?: "网络错误"}"
            file == null -> "下载失败"
            !AppUpdater.install(context, file) -> "请先允许安装未知来源应用，然后重试"
            else -> "正在安装 ${info.version}"
        }
        _ui.value = _ui.value.copy(appUpdateDownloading = false, message = message)
    }

    fun openPluginSettings(id: String) = guarded.launch {
        val list = runCatching { MusicRepository.pluginSettings(id) }.getOrDefault(emptyList())
        _ui.value = _ui.value.copy(settingsFor = id, pluginSettings = list)
    }

    fun closePluginSettings() {
        _ui.value = _ui.value.copy(settingsFor = "", pluginSettings = emptyList())
    }

    fun setPluginSetting(pluginId: String, key: String, value: String) = guarded.launch {
        runCatching { MusicRepository.setPluginSetting(pluginId, key, value) }
            .onSuccess {
                _ui.value = _ui.value.copy(
                    pluginSettings = MusicRepository.pluginSettings(pluginId),
                    message = "已保存"
                )
            }
            .onFailure { e -> _ui.value = _ui.value.copy(message = "保存失败：${e.message ?: "未知错误"}") }
    }

    fun askUninstall(id: String) { _ui.value = _ui.value.copy(confirmUninstall = id) }

    fun cancelUninstall() { _ui.value = _ui.value.copy(confirmUninstall = "") }

    fun confirmUninstall() = guarded.launch {
        val id = _ui.value.confirmUninstall
        _ui.value = _ui.value.copy(confirmUninstall = "")
        if (id.isBlank()) return@launch
        when (val result = PluginInstaller.uninstall(id)) {
            is PluginInstaller.Result.Ok -> {
                _ui.value = _ui.value.copy(message = "已卸载 ${id}")
                afterPluginListChanged()
            }
            is PluginInstaller.Result.Failed ->
                _ui.value = _ui.value.copy(message = "卸载失败：${result.message}")
        }
    }

    companion object {
        const val LOCAL_ID = "local"
        /** Builtin id of the host-owned 收藏 category shown for every source. */
        const val FAVORITES_NAV_ID = "favorites"

        /** Release builds seed these two plugins from GitHub on first boot. */
        val DEFAULT_PLUGIN_REPOS = listOf(
            "andy8401/mygo-music-cnradio",
            "andy8401/mygo-ximalaya-web-plugin"
        )
        private const val SEEDED_KEY = "github_defaults_seeded"
        /** Must match facade/detail.go's detailKinds(). */
        val DETAIL_KINDS = setOf("show", "album", "artist", "playlist")
    }
}
