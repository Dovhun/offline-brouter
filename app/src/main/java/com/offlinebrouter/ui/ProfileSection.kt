package com.offlinebrouter.ui

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.offlinebrouter.R
import com.offlinebrouter.databinding.ItemSegmentBinding
import com.offlinebrouter.databinding.SectionProfilesBinding
import com.offlinebrouter.storage.FileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UI controller for the Profiles (.brf) tab inside DataManagerSheet.
 */
class ProfileSection(
    private val context: Context,
    private val binding: SectionProfilesBinding,
    private val scope: CoroutineScope,
    private val fileStore: FileStore,
    private val onPickBrf: () -> Unit,
    private val onProfilesChanged: () -> Unit,
) {
    private val adapter = ProfileAdapter { info ->
        if (fileStore.deleteUserProfile(info.name)) {
            showStatus(context.getString(R.string.profile_deleted_fmt, info.name))
            refresh()
            onProfilesChanged()
        }
    }

    init {
        binding.importBrfBtn.setOnClickListener { onPickBrf() }
        binding.profilesRecycler.layoutManager = LinearLayoutManager(context)
        binding.profilesRecycler.adapter = adapter
        refresh()
    }

    fun onBrfUriSelected(uri: Uri) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { fileStore.importBrfFromSaf(uri) }
            result.fold(
                onSuccess = { info ->
                    showStatus(context.getString(R.string.profile_imported_ok, info.name))
                    refresh()
                    onProfilesChanged()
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

    private fun refresh() {
        adapter.submit(fileStore.listProfiles())
    }

    private fun showStatus(msg: String) {
        binding.profileStatusMessage.text = msg
        binding.profileStatusMessage.isVisible = true
    }

    private class ProfileAdapter(
        private val onDelete: (FileStore.ProfileInfo) -> Unit,
    ) : RecyclerView.Adapter<ProfileAdapter.Holder>() {

        private var items: List<FileStore.ProfileInfo> = emptyList()

        fun submit(newItems: List<FileStore.ProfileInfo>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemSegmentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val ctx = holder.itemView.context
            holder.binding.segmentName.text = item.name
            holder.binding.segmentSize.text = ctx.getString(
                if (item.isBundled) R.string.profile_bundled_badge else R.string.profile_custom_badge,
            )
            holder.binding.deleteSegmentBtn.isVisible = !item.isBundled
            holder.binding.deleteSegmentBtn.contentDescription = ctx.getString(R.string.delete_profile_desc)
            holder.binding.deleteSegmentBtn.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size

        class Holder(val binding: ItemSegmentBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
