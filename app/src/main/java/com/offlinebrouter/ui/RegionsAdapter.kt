package com.offlinebrouter.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.offlinebrouter.data.RegionStorage
import com.offlinebrouter.data.UkraineRegionsCatalog.RegionSpec
import com.offlinebrouter.databinding.ItemRegionBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * RecyclerView adapter rendering installed regions (Update + Delete icons) and available regions
 * (Download button) with compact size, routing status, and last-updated date.
 */
class RegionsAdapter(
    private val onDownload: (RegionRow) -> Unit,
    private val onUpdate: (RegionRow) -> Unit,
    private val onDelete: (RegionRow) -> Unit,
) : RecyclerView.Adapter<RegionsAdapter.Holder>() {

    data class RegionRow(
        val id: String,
        val title: String,
        val spec: RegionSpec?,
        val installed: RegionStorage.InstalledRegion?,
        val routingReady: Boolean,
        val isCustomViewport: Boolean = false,
    )

    private var items: List<RegionRow> = emptyList()
    private var busy: Boolean = false
    private val dateFormat = SimpleDateFormat("d MMM", Locale.US)

    fun submit(newItems: List<RegionRow>, isBusy: Boolean) {
        items = newItems
        busy = isBusy
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemRegionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = items[position]
        val b = holder.binding
        b.regionName.text = row.title

        val inst = row.installed
        if (inst != null) {
            val sizeStr = RegionStorage.formatBytes(inst.sizeBytes)
            val routeTag = if (row.routingReady) "Routing ✓" else "Routing missing"
            val dateStr = dateFormat.format(Date(inst.lastModifiedMs))
            b.regionSubtitle.text = "Map $sizeStr • $routeTag • $dateStr"

            b.regionDownloadBtn.isVisible = false
            b.regionUpdateBtn.isVisible = !row.isCustomViewport || inst.bbox != null
            b.regionDeleteBtn.isVisible = true
            b.regionUpdateBtn.isEnabled = !busy
            b.regionDeleteBtn.isEnabled = !busy
            b.regionUpdateBtn.alpha = if (busy) 0.4f else 1f
            b.regionDeleteBtn.alpha = if (busy) 0.4f else 1f
            b.regionUpdateBtn.setOnClickListener { onUpdate(row) }
            b.regionDeleteBtn.setOnClickListener { onDelete(row) }
        } else {
            b.regionSubtitle.text = if (row.routingReady) "Routing ✓ • Map not installed" else "Map + Routing"
            b.regionDownloadBtn.isVisible = true
            b.regionUpdateBtn.isVisible = false
            b.regionDeleteBtn.isVisible = false
            b.regionDownloadBtn.isEnabled = !busy
            b.regionDownloadBtn.setOnClickListener { onDownload(row) }
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemRegionBinding) : RecyclerView.ViewHolder(binding.root)
}
