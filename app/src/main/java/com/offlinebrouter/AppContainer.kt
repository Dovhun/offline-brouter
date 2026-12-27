package com.offlinebrouter

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.offlinebrouter.data.CombinedRegionDownloader
import com.offlinebrouter.data.DownloadStateHolder
import com.offlinebrouter.data.RegionStorage
import com.offlinebrouter.server.BRouterEngine
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.storage.ExportManager
import com.offlinebrouter.storage.FileStore
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.PmtilesExtractor
import com.offlinebrouter.storage.SegmentManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Single manual DI container owning app-scoped backend instances.
 */
class AppContainer private constructor(private val appContext: Context) {

    val segmentManager: SegmentManager = SegmentManager(appContext)
    val fileStore: FileStore = FileStore(appContext, segmentManager.profilesDir)
    val regionStorage: RegionStorage = RegionStorage(appContext, fileStore)
    val exportManager: ExportManager = ExportManager(appContext)
    val pmtilesExtractor: PmtilesExtractor = PmtilesExtractor()
    val combinedDownloader: CombinedRegionDownloader =
        CombinedRegionDownloader(appContext, segmentManager, regionStorage, pmtilesExtractor)
    val downloadStateHolder: DownloadStateHolder = DownloadStateHolder()
    @Volatile
    var lastViewport: Triple<Double, Double, BBox?>? = null
    val bRouterEngine: BRouterEngine = BRouterEngine(
        segmentDir = segmentManager.segmentsDir,
        profileDir = segmentManager.profilesDir,
    )

    init {
        fileStore.hasExtraBaseMaps = { regionStorage.listInstalledRegions().isNotEmpty() }
    }

    private var server: LocalHttpServer? = null
    private val lifecycleLock = Any()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val backendDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val backendScope = CoroutineScope(SupervisorJob() + backendDispatcher)

    suspend fun startBackendAsync() = withContext(backendDispatcher) { startBackend() }

    fun stopBackendAsync() {
        backendScope.launch { stopBackend() }
    }

    fun startBackend() = synchronized(lifecycleLock) {
        segmentManager.ensureSeeded()
        bRouterEngine.start()
        if (server?.isAlive == true) return@synchronized

        val newServer = LocalHttpServer(
            engine = bRouterEngine,
            profilesDir = segmentManager.profilesDir,
            tilesDir = fileStore.managedTilesDir,
            assetOpener = ::openWebAsset,
            port = LocalHttpServer.DEFAULT_PORT,
            tileSourceResolver = fileStore::openTileSource,
            profilesListProvider = { fileStore.listProfiles().map { it.name } },
            regionManifestProvider = regionStorage::buildManifestJson,
            regionSourceResolver = regionStorage::openRegionSource,
            hasBaseMapProvider = regionStorage::hasAnyBaseMap,
        )
        newServer.startServer()
        server = newServer
    }

    fun stopBackend() = synchronized(lifecycleLock) {
        server?.stopServer()
        server = null
        bRouterEngine.stop()
    }

    fun localizedContext(): Context = AppLocaleManager.localizedContext(appContext)

    fun effectiveLanguage(): String = AppLocaleManager.effectiveLanguage(appContext)

    fun isDeviceOnline(): Boolean = runCatching {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun openWebAsset(relativePath: String) = try {
        appContext.assets.open("web/$relativePath")
    } catch (_: IOException) {
        null
    }

    companion object {
        const val LOCAL_BASE_URL = "http://${LocalHttpServer.BIND_HOST}:${LocalHttpServer.DEFAULT_PORT}/"

        @Volatile
        private var instance: AppContainer? = null

        fun from(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}
