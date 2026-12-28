package com.offlinebrouter.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.R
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
        val coveredByName: String? = null,
    )

    private var items: List<RegionRow> = emptyList()
    private var busy: Boolean = false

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
        val ctx = holder.itemView.context
        val routeTag = ctx.getString(if (row.routingReady) R.string.regions_row_routing_ok else R.string.regions_row_routing_missing)
        b.regionName.text = row.title

        val inst = row.installed
        val coveredBy = row.coveredByName
        when {
            inst != null && coveredBy != null -> {
                val sizeStr = RegionStorage.formatBytes(inst.sizeBytes)
                b.regionSubtitle.text = ctx.getString(R.string.regions_row_duplicate_fmt, sizeStr, routeTag, coveredBy)
                b.regionIncludedLabel.isVisible = false
                b.regionDownloadBtn.isVisible = false
                b.regionUpdateBtn.isVisible = false
                b.regionDeleteBtn.isVisible = true
                b.regionDeleteBtn.isEnabled = !busy
                b.regionDeleteBtn.alpha = if (busy) 0.4f else 1f
                b.regionDeleteBtn.setOnClickListener { onDelete(row) }
            }
            inst != null -> {
                val sizeStr = RegionStorage.formatBytes(inst.sizeBytes)
                val dateFmt = SimpleDateFormat("d MMM", Locale.forLanguageTag(AppLocaleManager.effectiveLanguage(ctx)))
                val dateStr = dateFmt.format(Date(inst.lastModifiedMs))
                b.regionSubtitle.text = ctx.getString(R.string.regions_row_installed_fmt, sizeStr, routeTag, dateStr)
                b.regionIncludedLabel.isVisible = false
                b.regionDownloadBtn.isVisible = false
                b.regionUpdateBtn.isVisible = !row.isCustomViewport || inst.bbox != null
                b.regionDeleteBtn.isVisible = true
                b.regionUpdateBtn.isEnabled = !busy
                b.regionDeleteBtn.isEnabled = !busy
                b.regionUpdateBtn.alpha = if (busy) 0.4f else 1f
                b.regionDeleteBtn.alpha = if (busy) 0.4f else 1f
                b.regionUpdateBtn.setOnClickListener { onUpdate(row) }
                b.regionDeleteBtn.setOnClickListener { onDelete(row) }
            }
            coveredBy != null -> {
                b.regionSubtitle.text = ctx.getString(R.string.regions_row_covered_fmt, coveredBy, routeTag)
                b.regionIncludedLabel.isVisible = true
                b.regionDownloadBtn.isVisible = false
                b.regionUpdateBtn.isVisible = false
                b.regionDeleteBtn.isVisible = false
            }
            else -> {
                b.regionSubtitle.text = ctx.getString(
                    if (row.routingReady) R.string.regions_status_routing_only else R.string.regions_row_map_and_routing,
                )
                b.regionIncludedLabel.isVisible = false
                b.regionDownloadBtn.isVisible = true
                b.regionUpdateBtn.isVisible = false
                b.regionDeleteBtn.isVisible = false
                b.regionDownloadBtn.isEnabled = !busy
                b.regionDownloadBtn.setOnClickListener { onDownload(row) }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemRegionBinding) : RecyclerView.ViewHolder(binding.root)
}
