package com.offlinebrouter.ui

import android.content.Context
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.R
import com.offlinebrouter.data.DownloadStateHolder
import com.offlinebrouter.data.DownloadStateHolder.RegionDownloadState
import com.offlinebrouter.data.RegionDownloadService
import com.offlinebrouter.data.RegionStorage
import com.offlinebrouter.data.UkraineRegionsCatalog
import com.offlinebrouter.data.UkraineRegionsCatalog.RegionSpec
import com.offlinebrouter.databinding.SectionRegionsBinding
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.SegmentManager
import com.offlinebrouter.ui.RegionsAdapter.RegionRow
import java.util.Locale

/**
 * UI controller for Tab 1 (Regions): Current Map Center banner (polygon-accurate oblast detection),
 * Installed Summary + Update All, Uk/En search, and re-attachable ForegroundService progress.
 */
class RegionsSection(
    private val context: Context,
    private val binding: SectionRegionsBinding,
    private val regionStorage: RegionStorage,
    private val segmentManager: SegmentManager,
    private val downloadStateHolder: DownloadStateHolder,
    private val centerLat: Double?,
    private val centerLon: Double?,
    private val viewportBbox: BBox?,
    private val focusRegionId: String? = null,
    private val sourceUrlOverrideProvider: () -> String?,
    private val errorMessageFormatter: (String) -> String = { it },
    private val onDataChanged: (mapsChanged: Boolean) -> Unit,
) {
    private var searchQuery: String = ""
    private var downloadRunning: Boolean = downloadStateHolder.state.value.isRunning
    private val currentOblast: RegionSpec? =
        focusRegionId?.let { UkraineRegionsCatalog.findById(it) }
            ?: if (centerLat != null && centerLon != null) UkraineRegionsCatalog.findRegionForPoint(centerLat, centerLon) else null

    private val adapter = RegionsAdapter(
        onDownload = { row -> row.spec?.let { startRegion(it, forceUpdate = false) } },
        onUpdate = { row ->
            when {
                row.spec != null -> startRegion(row.spec, forceUpdate = true)
                row.isCustomViewport && row.installed?.bbox != null -> startViewport(row.installed.bbox)
            }
        },
        onDelete = ::deleteRegion,
    )

    init {
        binding.regionsRecycler.layoutManager = LinearLayoutManager(context)
        binding.regionsRecycler.adapter = adapter
        binding.updateAllBtn.setOnClickListener { startUpdateAll() }
        binding.cancelRegionOpBtn.setOnClickListener { downloadStateHolder.requestCancel() }
        binding.regionSearchInput.doAfterTextChanged { s ->
            searchQuery = s?.toString().orEmpty()
            refresh()
        }
        onDownloadStateChanged(downloadStateHolder.state.value)
        refresh()
    }

    fun onDownloadStateChanged(state: RegionDownloadState) {
        val busyChanged = downloadRunning != state.isRunning
        downloadRunning = state.isRunning
        binding.regionProgressCard.isVisible = state.isRunning
        if (state.isRunning) {
            binding.regionProgressHeadline.text = state.headline
            binding.regionProgressDetail.text = state.detail
            binding.regionProgressBar.isIndeterminate = state.percent == null
            if (state.percent != null) binding.regionProgressBar.progress = state.percent
            binding.regionStatusMessage.isVisible = false
        } else if (!state.message.isNullOrBlank()) {
            val formatted = if (state.status == DownloadStateHolder.Status.FAILED) {
                errorMessageFormatter(state.message)
            } else {
                state.message
            }
            showStatus(formatted)
        }
        if (busyChanged) refresh()
    }

    fun refresh() {
        val installedList = regionStorage.listInstalledRegions()
        val installedById = installedList.associateBy { it.regionId }
        val installedSegments = segmentManager.listInstalledSegments().map { it.name }.toSet()

        bindCurrentAreaBanner(installedById, installedSegments, downloadRunning)
        bindInstalledSummary(installedList, downloadRunning)
        adapter.submit(buildRows(installedList, installedById, installedSegments), downloadRunning)
    }

    private fun bindCurrentAreaBanner(
        installedById: Map<String, RegionStorage.InstalledRegion>,
        installedSegments: Set<String>,
        busy: Boolean,
    ) {
        val coordsTag = if (centerLat != null && centerLon != null) {
            String.format(Locale.US, "%.3f°N, %.3f°E", centerLat, centerLon)
        } else {
            null
        }
        val oblast = currentOblast
        val lang = AppLocaleManager.effectiveLanguage(context)
        if (oblast != null) {
            val inst = installedById[oblast.id]
            val routingOk = isRoutingReady(oblast.bbox, installedSegments)
            val statusPart = when {
                inst != null && routingOk ->
                    context.getString(R.string.regions_status_map_and_routing, RegionStorage.formatBytes(inst.sizeBytes))
                inst != null ->
                    context.getString(R.string.regions_status_map_only, RegionStorage.formatBytes(inst.sizeBytes))
                routingOk -> context.getString(R.string.regions_status_routing_only)
                else -> context.getString(R.string.regions_status_not_installed)
            }
            binding.currentAreaTitle.text = oblast.displayName(lang)
            binding.currentAreaSubtitle.text = listOfNotNull(statusPart, coordsTag).joinToString(" • ")
            binding.currentAreaActionBtn.setText(if (inst != null) R.string.update_button else R.string.download_button)
            binding.currentAreaActionBtn.isEnabled = !busy
            binding.currentAreaActionBtn.setOnClickListener { startRegion(oblast, forceUpdate = inst != null) }
        } else {
            binding.currentAreaTitle.setText(R.string.regions_outside_ukraine)
            val base = context.getString(
                if (viewportBbox != null) R.string.regions_outside_sub_viewport else R.string.regions_outside_sub_pan,
            )
            binding.currentAreaSubtitle.text = listOfNotNull(base, coordsTag).joinToString(" • ")
            binding.currentAreaActionBtn.setText(R.string.regions_dl_viewport_combined)
            binding.currentAreaActionBtn.isEnabled = !busy && viewportBbox != null
            binding.currentAreaActionBtn.setOnClickListener { viewportBbox?.let(::startViewport) }
        }
    }

    private fun bindInstalledSummary(installedList: List<RegionStorage.InstalledRegion>, busy: Boolean) {
        val count = installedList.size
        binding.installedSummaryCard.isVisible = count > 0
        if (count == 0) return
        val sizeStr = RegionStorage.formatBytes(installedList.sumOf { it.sizeBytes })
        binding.installedSummaryText.text = if (count == 1) {
            context.getString(R.string.regions_installed_summary_one, sizeStr)
        } else {
            context.getString(R.string.regions_installed_summary_many, count, sizeStr)
        }
        binding.updateAllBtn.isEnabled = !busy
    }

    private fun buildRows(
        installedList: List<RegionStorage.InstalledRegion>,
        installedById: Map<String, RegionStorage.InstalledRegion>,
        installedSegments: Set<String>,
    ): List<RegionRow> {
        val lang = AppLocaleManager.effectiveLanguage(context)
        val matches = UkraineRegionsCatalog.search(searchQuery)
        val installedRows = ArrayList<RegionRow>()
        val presetRows = ArrayList<RegionRow>()
        val oblastRows = ArrayList<RegionRow>()

        for (spec in matches) {
            val inst = installedById[spec.id]
            val row = RegionRow(spec.id, spec.displayName(lang), spec, inst, isRoutingReady(spec.bbox, installedSegments))
            when {
                inst != null -> installedRows.add(row)
                spec.isPreset -> presetRows.add(row)
                else -> oblastRows.add(row)
            }
        }
        val q = searchQuery.trim().lowercase()
        val viewportTitle = context.getString(R.string.regions_custom_viewport_label)
        for (extra in installedList) {
            if (UkraineRegionsCatalog.findById(extra.regionId) != null) continue
            if (q.isNotEmpty() && !viewportTitle.lowercase().contains(q)) continue
            val routingOk = extra.bbox?.let { isRoutingReady(it, installedSegments) } ?: false
            installedRows.add(RegionRow(extra.regionId, viewportTitle, null, extra, routingOk, isCustomViewport = true))
        }
        return installedRows + presetRows + oblastRows
    }

    private fun isRoutingReady(bbox: BBox, installedSegments: Set<String>): Boolean =
        UkraineRegionsCatalog.requiredRd5Tiles(bbox).all { it in installedSegments }

    private fun startRegion(spec: RegionSpec, forceUpdate: Boolean) {
        if (downloadRunning) return
        RegionDownloadService.startRegion(context, spec.id, forceUpdate, sourceUrlOverrideProvider())
    }

    private fun startViewport(bbox: BBox) {
        if (downloadRunning) return
        RegionDownloadService.startViewport(context, bbox, sourceUrlOverrideProvider())
    }

    private fun startUpdateAll() {
        if (downloadRunning) return
        RegionDownloadService.startUpdateAll(context, sourceUrlOverrideProvider())
    }

    private fun deleteRegion(row: RegionRow) {
        if (downloadRunning) return
        val remaining = regionStorage.listInstalledRegions().filter { it.regionId != row.id }
        val remainingCatalogIds = remaining.mapNotNull { UkraineRegionsCatalog.findById(it.regionId)?.id }
        val remainingExtraBboxes = remaining.filter { UkraineRegionsCatalog.findById(it.regionId) == null }
            .mapNotNull { it.bbox }
        val allSegments = segmentManager.listInstalledSegments().map { it.name }
        val orphans = UkraineRegionsCatalog.orphanedRd5TilesAfterDeleting(
            deletedRegionId = row.id,
            remainingInstalledRegionIds = remainingCatalogIds,
            allInstalledRd5Files = allSegments,
            deletedBbox = row.installed?.bbox,
            remainingExtraBboxes = remainingExtraBboxes,
        )
        regionStorage.deleteRegion(row.id)
        for (tile in orphans) segmentManager.deleteSegment(tile)
        showStatus(
            if (orphans.isNotEmpty()) {
                context.getString(R.string.regions_deleted_with_orphans_fmt, row.title, orphans.size)
            } else {
                context.getString(R.string.regions_deleted_fmt, row.title)
            },
        )
        refresh()
        onDataChanged(true)
    }

    private fun showStatus(msg: String) {
        binding.regionStatusMessage.text = msg
        binding.regionStatusMessage.isVisible = true
    }
}
