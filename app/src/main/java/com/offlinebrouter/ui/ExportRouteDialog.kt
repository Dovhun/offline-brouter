package com.offlinebrouter.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.garmin.fit.Sport
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.offlinebrouter.AppContainer
import com.offlinebrouter.R
import com.offlinebrouter.databinding.DialogExportRouteBinding
import com.offlinebrouter.fit.FitCourseEncoder
import com.offlinebrouter.fit.GeoJsonRouteParser
import com.offlinebrouter.storage.ExportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native export bottom sheet converting the active route to binary Garmin .fit (Share or SAF Save)
 * or .gpx (Share), with Cyrillic -> ASCII preview and Sport override.
 */
class ExportRouteDialog : BottomSheetDialogFragment() {

    private var _binding: DialogExportRouteBinding? = null
    private val binding get() = _binding!!

    private lateinit var exportManager: ExportManager
    private var parsedRoute: GeoJsonRouteParser.ParsedRoute? = null

    private val saveFitLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(ExportManager.MIME_FIT)) { uri ->
            val mgr = AppContainer.from(requireContext()).exportManager
            if (uri == null) {
                mgr.pendingSaveCourse = null
                return@registerForActivityResult
            }
            val course = mgr.pendingSaveCourse
            mgr.pendingSaveCourse = null
            if (course == null) {
                Toast.makeText(requireContext(), R.string.export_no_route, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { mgr.writeBytesToUri(uri, course.bytes) } }
                res.onSuccess {
                    val kb = (course.bytes.size / 1024.0).coerceAtLeast(0.1)
                    Toast.makeText(requireContext(), getString(R.string.export_saved_fmt, course.fileName, kb), Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(requireContext(), getString(R.string.export_save_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogExportRouteBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        exportManager = AppContainer.from(requireContext()).exportManager
        val pending = exportManager.pendingRoute
        if (pending == null) {
            Toast.makeText(requireContext(), R.string.export_no_route, Toast.LENGTH_SHORT).show()
            dismiss()
            return
        }

        val initialName = pending.name.ifBlank { getString(R.string.export_default_name) }
        parsedRoute = runCatching { GeoJsonRouteParser.parse(pending.geoJson, initialName) }.getOrNull()
        val route = parsedRoute
        if (route == null) {
            Toast.makeText(requireContext(), R.string.export_parse_failed, Toast.LENGTH_LONG).show()
            dismiss()
            return
        }

        val inferredSport = FitCourseEncoder.inferSport(pending.profile)
        binding.sportAuto.text = getString(
            R.string.sport_auto_fmt,
            if (inferredSport == Sport.HIKING) getString(R.string.sport_hiking) else getString(R.string.sport_cycling),
        )
        binding.routeStatsText.text = getString(
            R.string.export_stats_fmt,
            route.totalDistanceMeters / 1000.0,
            route.totalAscentMeters.toInt(),
            route.points.size,
            minOf(route.turnCues.size, FitCourseEncoder.MAX_COURSE_POINTS),
        )

        binding.courseNameInput.setText(initialName)
        updateAsciiPreview(initialName)
        binding.courseNameInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = updateAsciiPreview(s?.toString().orEmpty())
            },
        )

        binding.bleUploadBtn.setOnClickListener { encodeFitAndRun(pending, FitAction.BLE_UPLOAD) }
        binding.openGarminConnectBtn.setOnClickListener { encodeFitAndRun(pending, FitAction.OPEN_GARMIN_CONNECT) }
        binding.saveFitBtn.setOnClickListener { encodeFitAndRun(pending, FitAction.SAVE_SAF) }
        binding.shareFitBtn.setOnClickListener { encodeFitAndRun(pending, FitAction.SHARE) }
        binding.shareGpxBtn.setOnClickListener { shareGpx(pending) }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun updateAsciiPreview(rawName: String) {
        val sanitized = FitCourseEncoder.sanitizeCourseName(rawName, parsedRoute)
        binding.garminAsciiPreview.text = getString(R.string.garmin_name_preview, sanitized)
    }

    private fun selectedSportOverride(): Sport? = when (binding.sportRadioGroup.checkedRadioButtonId) {
        R.id.sportHiking -> Sport.HIKING
        R.id.sportCycling -> Sport.CYCLING
        else -> null
    }

    private fun encodeFitAndRun(pending: ExportManager.PendingRoute, action: FitAction) {
        val name = binding.courseNameInput.text?.toString().orEmpty().ifBlank { getString(R.string.export_default_name) }
        val sportOverride = selectedSportOverride()
        setButtonsEnabled(false)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { exportManager.encodeFitCourse(pending.geoJson, name, pending.profile, sportOverride) }
            }
            setButtonsEnabled(true)
            result.onSuccess { encoded ->
                when (action) {
                    FitAction.BLE_UPLOAD -> launchBleUpload(encoded)
                    FitAction.OPEN_GARMIN_CONNECT -> openInGarminConnect(encoded)
                    FitAction.SAVE_SAF -> {
                        exportManager.pendingSaveCourse = encoded
                        saveFitLauncher.launch(encoded.fileName)
                    }
                    FitAction.SHARE -> shareEncodedFit(encoded)
                }
            }.onFailure { err ->
                Toast.makeText(requireContext(), getString(R.string.export_fit_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchBleUpload(encoded: ExportManager.EncodedCourse) {
        exportManager.pendingFitUpload = encoded
        if (!isAdded) return
        val fm = parentFragmentManager
        if (fm.isStateSaved) return
        dismissAllowingStateLoss()
        if (fm.findFragmentByTag(BleUploadDialog.TAG) == null) {
            BleUploadDialog().show(fm, BleUploadDialog.TAG)
        }
    }

    private fun openInGarminConnect(encoded: ExportManager.EncodedCourse) {
        viewLifecycleOwner.lifecycleScope.launch {
            val fileResult = withContext(Dispatchers.IO) {
                runCatching { exportManager.writeExportFile(encoded.fileName, encoded.bytes, requiredExtension = ".fit") }
            }
            fileResult.onSuccess { file ->
                runCatching {
                    exportManager.openInGarminConnectOrChooser(
                        hostContext = requireContext(),
                        file = file,
                        mimeType = ExportManager.MIME_FIT,
                        chooserTitle = getString(R.string.open_with_chooser_title),
                    )
                }.onFailure { err ->
                    Toast.makeText(requireContext(), getString(R.string.export_open_fit_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                Toast.makeText(requireContext(), getString(R.string.export_prepare_fit_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun shareEncodedFit(encoded: ExportManager.EncodedCourse) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    exportManager.writeAndCreateShareIntent(encoded.fileName, encoded.bytes, ExportManager.MIME_FIT)
                }
            }
            res.onSuccess { intent ->
                startActivity(Intent.createChooser(intent, getString(R.string.share_fit_button)))
            }.onFailure { err ->
                Toast.makeText(requireContext(), getString(R.string.export_share_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun shareGpx(pending: ExportManager.PendingRoute) {
        val name = binding.courseNameInput.text?.toString().orEmpty().ifBlank { getString(R.string.export_default_name) }
        val route = parsedRoute
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { exportManager.createGpxShareIntent(name, pending.gpx, route) }
            }
            res.onSuccess { intent ->
                startActivity(Intent.createChooser(intent, getString(R.string.share_gpx_button)))
            }.onFailure { err ->
                Toast.makeText(requireContext(), getString(R.string.export_gpx_share_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        binding.bleUploadBtn.isEnabled = enabled
        binding.openGarminConnectBtn.isEnabled = enabled
        binding.saveFitBtn.isEnabled = enabled
        binding.shareFitBtn.isEnabled = enabled
        binding.shareGpxBtn.isEnabled = enabled
    }

    private enum class FitAction { BLE_UPLOAD, OPEN_GARMIN_CONNECT, SAVE_SAF, SHARE }

    companion object {
        const val TAG = "ExportRouteDialog"
    }
}
