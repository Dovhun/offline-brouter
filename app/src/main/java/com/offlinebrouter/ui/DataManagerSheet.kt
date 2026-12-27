package com.offlinebrouter.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import com.offlinebrouter.AppContainer
import com.offlinebrouter.R
import com.offlinebrouter.databinding.SheetDataManagerBinding
import com.offlinebrouter.storage.FileStore.TileSlot
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import kotlinx.coroutines.launch

/**
 * 3-tab Offline Data Manager bottom sheet: Regions (default), Profiles, and Advanced.
 * Observes AppContainer.downloadStateHolder so ForegroundService downloads survive closing/locking.
 */
class DataManagerSheet : BottomSheetDialogFragment() {

    interface Host {
        fun onOfflineLayersChanged()
        fun onProfilesChanged()
    }

    private var _binding: SheetDataManagerBinding? = null
    private val binding get() = _binding!!

    private var regionsSection: RegionsSection? = null
    private var batteryOptBanner: BatteryOptBannerController? = null
    private var profileSection: ProfileSection? = null
    private var advancedSection: AdvancedSection? = null
    private var pendingTileSlot: TileSlot = TileSlot.BASE
    private val notifPermission = NotificationPermissionRequester(this) { requireContext() }

    private val pmtilesPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) advancedSection?.onSafUriSelected(pendingTileSlot, uri)
        }

    private val brfPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) profileSection?.onBrfUriSelected(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_PENDING_TILE_SLOT)?.let { name ->
            pendingTileSlot = runCatching { TileSlot.valueOf(name) }.getOrDefault(TileSlot.BASE)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_TILE_SLOT, pendingTileSlot.name)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetDataManagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val container = AppContainer.from(requireContext())
        val (lat, lon) = readCenterArgs()
        val bbox = readBboxArgs()
        val initialTab = (arguments?.getInt(ARG_INITIAL_TAB, TAB_REGIONS) ?: TAB_REGIONS).coerceIn(0, 2)
        val focusRegionId = arguments?.getString(ARG_FOCUS_REGION)?.ifBlank { null }
        val prefillTileId = arguments?.getString(ARG_PREFILL_TILE)?.ifBlank { null }
        val host = activity as? Host

        val onDataChanged: (Boolean) -> Unit = { mapsChanged ->
            regionsSection?.refresh()
            advancedSection?.refresh()
            if (mapsChanged) host?.onOfflineLayersChanged()
        }

        advancedSection = AdvancedSection(
            context = requireContext(),
            binding = binding.advancedSection,
            scope = viewLifecycleOwner.lifecycleScope,
            fileStore = container.fileStore,
            segmentManager = container.segmentManager,
            downloadStateHolder = container.downloadStateHolder,
            viewportBbox = bbox,
            prefillTileId = prefillTileId,
            isOnlineProvider = container::isDeviceOnline,
            cachedProtomapsUrlProvider = container.combinedDownloader::peekCachedProtomapsUrl,
            protomapsUrlResolver = { container.combinedDownloader.resolveProtomapsUrl() },
            onPickSaf = { slot -> pendingTileSlot = slot; pmtilesPicker.launch(arrayOf("*/*")) },
            onDataChanged = onDataChanged,
        )
        batteryOptBanner = BatteryOptBannerController(requireContext(), binding.regionsSection)
        regionsSection = RegionsSection(
            context = requireContext(),
            binding = binding.regionsSection,
            regionStorage = container.regionStorage,
            segmentManager = container.segmentManager,
            downloadStateHolder = container.downloadStateHolder,
            centerLat = lat,
            centerLon = lon,
            viewportBbox = bbox,
            focusRegionId = focusRegionId,
            sourceUrlOverrideProvider = { advancedSection?.sourceUrlOverride() },
            errorMessageFormatter = { msg -> batteryOptBanner?.formatErrorMessage(msg) ?: msg },
            onDataChanged = onDataChanged,
        )
        profileSection = ProfileSection(
            context = requireContext(),
            binding = binding.profilesSection,
            scope = viewLifecycleOwner.lifecycleScope,
            fileStore = container.fileStore,
            onPickBrf = { brfPicker.launch(arrayOf("*/*")) },
            onProfilesChanged = { host?.onProfilesChanged() },
        )

        observeDownloadState(container, onDataChanged)
        setupTabs(initialTab)
        // Request POST_NOTIFICATIONS once on sheet open rather than when tapping Download
        // so starting the ForegroundService is never interrupted by a permission dialog.
        notifPermission.requestOnceIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        batteryOptBanner?.refresh()
    }

    override fun onDestroyView() {
        // Do NOT cancel RegionDownloadService here so downloads survive closing the sheet / locking screen.
        batteryOptBanner = null
        regionsSection = null
        profileSection = null
        advancedSection = null
        _binding = null
        super.onDestroyView()
    }

    private fun observeDownloadState(container: AppContainer, onDataChanged: (Boolean) -> Unit) {
        val holder = container.downloadStateHolder
        var lastDataToken = holder.state.value.dataChangedToken
        var lastMapsToken = holder.state.value.mapsChangedToken

        viewLifecycleOwner.lifecycleScope.launch {
            holder.state.collect { st ->
                regionsSection?.onDownloadStateChanged(st)
                advancedSection?.onDownloadStateChanged(st)
                val dataBumped = st.dataChangedToken != lastDataToken
                val mapsBumped = st.mapsChangedToken != lastMapsToken
                if (dataBumped || mapsBumped) {
                    lastDataToken = st.dataChangedToken
                    lastMapsToken = st.mapsChangedToken
                    onDataChanged(mapsBumped)
                }
            }
        }
    }

    private fun setupTabs(initialTab: Int) {
        val tabs = binding.dataTabs
        tabs.addTab(tabs.newTab().setText(R.string.tab_regions))
        tabs.addTab(tabs.newTab().setText(R.string.tab_profiles))
        tabs.addTab(tabs.newTab().setText(R.string.tab_advanced))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.getTabAt(initialTab)?.select()
        showTab(initialTab)
    }

    private fun showTab(index: Int) {
        binding.regionsSection.root.isVisible = index == 0
        binding.profilesSection.root.isVisible = index == 1
        binding.advancedSection.root.isVisible = index == 2
    }

    private fun readCenterArgs(): Pair<Double?, Double?> {
        val a = arguments ?: return null to null
        if (!a.containsKey(ARG_LAT) || !a.containsKey(ARG_LON)) return null to null
        return a.getDouble(ARG_LAT) to a.getDouble(ARG_LON)
    }

    private fun readBboxArgs(): BBox? {
        val a = arguments ?: return null
        if (!a.containsKey(ARG_WEST)) return null
        return runCatching {
            BBox(a.getDouble(ARG_WEST), a.getDouble(ARG_SOUTH), a.getDouble(ARG_EAST), a.getDouble(ARG_NORTH))
        }.getOrNull()
    }

    companion object {
        const val TAG = "DataManagerSheet"
        const val TAB_REGIONS = 0
        const val TAB_ADVANCED = 2
        private const val ARG_LAT = "lat"
        private const val ARG_LON = "lon"
        private const val ARG_WEST = "west"
        private const val ARG_SOUTH = "south"
        private const val ARG_EAST = "east"
        private const val ARG_NORTH = "north"
        private const val ARG_INITIAL_TAB = "initial_tab"
        private const val ARG_FOCUS_REGION = "focus_region"
        private const val ARG_PREFILL_TILE = "prefill_tile"
        private const val STATE_PENDING_TILE_SLOT = "pending_tile_slot"

        fun newInstance(
            lat: Double,
            lon: Double,
            bbox: BBox? = null,
            initialTab: Int = TAB_REGIONS,
            focusRegionId: String? = null,
            prefillTileId: String? = null,
        ): DataManagerSheet = DataManagerSheet().apply {
            val bundle = bundleOf(ARG_LAT to lat, ARG_LON to lon, ARG_INITIAL_TAB to initialTab)
            if (bbox != null) {
                bundle.putDouble(ARG_WEST, bbox.west)
                bundle.putDouble(ARG_SOUTH, bbox.south)
                bundle.putDouble(ARG_EAST, bbox.east)
                bundle.putDouble(ARG_NORTH, bbox.north)
            }
            if (!focusRegionId.isNullOrBlank()) bundle.putString(ARG_FOCUS_REGION, focusRegionId)
            if (!prefillTileId.isNullOrBlank()) bundle.putString(ARG_PREFILL_TILE, prefillTileId)
            arguments = bundle
        }
    }
}
