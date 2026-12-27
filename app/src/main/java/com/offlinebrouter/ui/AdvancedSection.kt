package com.offlinebrouter.ui

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.offlinebrouter.R
import com.offlinebrouter.data.DownloadStateHolder
import com.offlinebrouter.data.DownloadStateHolder.RegionDownloadState
import com.offlinebrouter.data.RegionDownloadService
import com.offlinebrouter.data.RegionStorage
import com.offlinebrouter.databinding.ItemSegmentBinding
import com.offlinebrouter.databinding.SectionAdvancedBinding
import com.offlinebrouter.storage.FileStore
import com.offlinebrouter.storage.FileStore.TileSlot
import com.offlinebrouter.storage.PmtilesBboxPlanner
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.SegmentManager
import com.offlinebrouter.storage.SegmentTileMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * UI controller for Tab 3 (Advanced): ForegroundService z15 viewport + manual .rd5 downloads,
 * editable Protomaps URL, and zero-copy SAF / legacy .pmtiles management.
 */
class AdvancedSection(
    private val context: Context,
    private val binding: SectionAdvancedBinding,
    private val scope: CoroutineScope,
    private val fileStore: FileStore,
    private val segmentManager: SegmentManager,
    private val downloadStateHolder: DownloadStateHolder,
    private val viewportBbox: BBox?,
    private val prefillTileId: String? = null,
    private val isOnlineProvider: () -> Boolean = { false },
    private val cachedProtomapsUrlProvider: () -> String? = { null },
    private val protomapsUrlResolver: suspend () -> String? = {
        withContext(Dispatchers.IO) { PmtilesBboxPlanner.resolveLatestProtomapsUrl() }
    },
    private val onPickSaf: (TileSlot) -> Unit,
    private val onDataChanged: (mapsChanged: Boolean) -> Unit,
) {
    private var serviceRunning: Boolean = downloadStateHolder.state.value.isRunning
    private val segmentAdapter = SegmentAdapter { info ->
        segmentManager.deleteSegment(info.name)
        refresh()
        onDataChanged(false)
    }

    init {
        binding.segmentsRecycler.layoutManager = LinearLayoutManager(context)
        binding.segmentsRecycler.adapter = segmentAdapter
        setupControls()
        if (!prefillTileId.isNullOrBlank()) binding.tileInput.setText(prefillTileId)
        onDownloadStateChanged(downloadStateHolder.state.value)
        refresh()
        resolveProtomapsUrl()
    }

    fun sourceUrlOverride(): String? {
        val raw = binding.sourceUrlInput.text?.toString()?.trim().orEmpty()
        return raw.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    fun onDownloadStateChanged(state: RegionDownloadState) {
        serviceRunning = state.isRunning
        binding.advProgressContainer.isVisible = state.isRunning
        if (state.isRunning) {
            binding.advProgressText.text =
                if (state.detail.isNotEmpty()) "${state.headline}: ${state.detail}" else state.headline
            binding.advProgressBar.isIndeterminate = state.percent == null
            if (state.percent != null) binding.advProgressBar.progress = state.percent
            binding.advStatusMessage.isVisible = false
        } else if (!state.message.isNullOrBlank()) {
            showStatus(state.message)
        }
        updateButtonsEnabled()
    }

    fun refresh() {
        val base = fileStore.getTileSlotStatus(TileSlot.BASE)
        binding.baseMapStatus.text = formatSlot(base)
        binding.clearBaseMapBtn.isEnabled = base != null

        val contours = fileStore.getTileSlotStatus(TileSlot.CONTOURS)
        binding.contoursMapStatus.text = formatSlot(contours)
        binding.clearContoursBtn.isEnabled = contours != null

        val segments = segmentManager.listInstalledSegments()
        segmentAdapter.submit(segments)
        binding.emptySegmentsText.isVisible = segments.isEmpty()
        updateButtonsEnabled()
    }

    fun onSafUriSelected(slot: TileSlot, uri: Uri) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { fileStore.importPmtilesFromSaf(slot, uri) }
            result.fold(
                onSuccess = { st ->
                    showStatus(context.getString(R.string.advanced_saf_loaded_fmt, st.displayName, RegionStorage.formatBytes(st.sizeBytes)))
                    refresh()
                    onDataChanged(true)
                },
                onFailure = { err ->
                    showStatus(
                        context.getString(
                            R.string.profile_import_failed,
                            err.message ?: context.getString(R.string.profile_invalid_default),
                        ),
                    )
                },
            )
        }
    }

    private fun setupControls() {
        binding.advViewportBtn.setOnClickListener {
            val bbox = viewportBbox ?: return@setOnClickListener
            if (!serviceRunning) RegionDownloadService.startViewport(context, bbox, sourceUrlOverride())
        }
        binding.advCancelBtn.setOnClickListener { downloadStateHolder.requestCancel() }
        binding.clearBaseMapBtn.setOnClickListener {
            fileStore.clearTileSlot(TileSlot.BASE); refresh(); onDataChanged(true)
        }
        binding.clearContoursBtn.setOnClickListener {
            fileStore.clearTileSlot(TileSlot.CONTOURS); refresh(); onDataChanged(true)
        }
        binding.importBaseSafBtn.setOnClickListener { onPickSaf(TileSlot.BASE) }
        binding.importContoursSafBtn.setOnClickListener { onPickSaf(TileSlot.CONTOURS) }
        binding.manualDownloadBtn.setOnClickListener {
            if (serviceRunning) return@setOnClickListener
            val tile = SegmentTileMath.normalizeUserInput(binding.tileInput.text?.toString().orEmpty())
            if (tile == null) showStatus(context.getString(R.string.invalid_tile_input))
            else RegionDownloadService.startSegment(context, tile)
        }
    }

    private fun resolveProtomapsUrl() {
        val cached = cachedProtomapsUrlProvider()
        if (!cached.isNullOrBlank()) {
            binding.sourceUrlInput.setText(cached)
            return
        }
        if (!isOnlineProvider()) return
        val placeholder = context.getString(R.string.map_resolving_url)
        binding.sourceUrlInput.setText(placeholder)
        scope.launch {
            val resolved = runCatching { protomapsUrlResolver() }.getOrNull()
            if (binding.sourceUrlInput.text?.toString() == placeholder) {
                binding.sourceUrlInput.setText(resolved.orEmpty())
            }
        }
    }

    private fun updateButtonsEnabled() {
        binding.advViewportBtn.isEnabled = !serviceRunning && viewportBbox != null
        binding.manualDownloadBtn.isEnabled = !serviceRunning
        binding.importBaseSafBtn.isEnabled = !serviceRunning
        binding.importContoursSafBtn.isEnabled = !serviceRunning
    }

    private fun formatSlot(status: FileStore.TileSlotStatus?): String {
        if (status == null) return context.getString(R.string.map_not_loaded)
        val kind = context.getString(if (status.isSaf) R.string.advanced_slot_saf else R.string.advanced_slot_local)
        return String.format(Locale.US, "%s (%s, %s)", status.displayName, RegionStorage.formatBytes(status.sizeBytes), kind)
    }

    private fun showStatus(msg: String) {
        binding.advStatusMessage.text = msg
        binding.advStatusMessage.isVisible = true
    }

    private class SegmentAdapter(
        private val onDelete: (SegmentManager.SegmentInfo) -> Unit,
    ) : RecyclerView.Adapter<SegmentAdapter.Holder>() {
        private var items: List<SegmentManager.SegmentInfo> = emptyList()
        fun submit(newItems: List<SegmentManager.SegmentInfo>) { items = newItems; notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemSegmentBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.binding.segmentName.text = item.name
            holder.binding.segmentSize.text = RegionStorage.formatBytes(item.sizeBytes)
            holder.binding.deleteSegmentBtn.setOnClickListener { onDelete(item) }
        }
        override fun getItemCount(): Int = items.size
        class Holder(val binding: ItemSegmentBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
