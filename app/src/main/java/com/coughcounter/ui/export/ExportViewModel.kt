package com.coughcounter.ui.export

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.export.ExportException
import com.coughcounter.data.export.ExportManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for [ExportScreen].
 *
 * Drives the export lifecycle:
 *  - Idle → user taps "Export ZIP"
 *  - Building → [ExportManager.buildExportZip] in progress
 *  - Ready(uri) → content:// URI returned; UI launches ShareSheet
 *  - Error(message) → user-friendly message displayed
 *
 * [resetState] is called by the UI after the ShareSheet is launched so the user can
 * trigger another export without re-opening the screen.
 */
@HiltViewModel
class ExportViewModel @Inject constructor(
    private val exportManager: ExportManager,
) : ViewModel() {

    companion object {
        private const val TAG = "ExportViewModel"
        internal const val MSG_NO_LABELED_EVENTS = "No labeled events to export yet."
        internal const val MSG_EXPORT_FAILED = "Export failed. Please try again."
    }

    sealed class ExportUiState {
        object Idle : ExportUiState()
        object Building : ExportUiState()
        data class Ready(val uri: Uri) : ExportUiState()
        data class Error(val message: String) : ExportUiState()
    }

    private val _uiState = MutableStateFlow<ExportUiState>(ExportUiState.Idle)

    /** Current export UI state; collected by [ExportScreen]. */
    val uiState: StateFlow<ExportUiState> = _uiState.asStateFlow()

    /**
     * Initiates the export:
     *  1. Sets state to [ExportUiState.Building].
     *  2. Calls [ExportManager.buildExportZip] on [viewModelScope].
     *  3. On success → [ExportUiState.Ready] with the returned `content://` URI.
     *  4. On [ExportException] (no labeled events) → user-friendly [ExportUiState.Error].
     *  5. On any other exception → generic [ExportUiState.Error].
     */
    fun startExport() {
        if (_uiState.value is ExportUiState.Building) return
        viewModelScope.launch {
            _uiState.value = ExportUiState.Building
            try {
                val uri = exportManager.buildExportZip()
                _uiState.value = ExportUiState.Ready(uri)
            } catch (e: ExportException) {
                Log.w(TAG, "Export failed (ExportException): ${e.message}")
                _uiState.value = ExportUiState.Error(MSG_NO_LABELED_EVENTS)
            } catch (e: Exception) {
                Log.e(TAG, "Export failed (unexpected): ${e.message}", e)
                _uiState.value = ExportUiState.Error(MSG_EXPORT_FAILED)
            }
        }
    }

    /** Resets state to [ExportUiState.Idle]. Call this after the ShareSheet is launched. */
    fun resetState() {
        _uiState.value = ExportUiState.Idle
    }
}
