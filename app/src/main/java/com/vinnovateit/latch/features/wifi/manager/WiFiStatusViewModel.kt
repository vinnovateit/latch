package com.vinnovateit.latch.features.wifi.manager

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vinnovateit.latch.core.wifi.ConnectionStatus
import com.vinnovateit.latch.platform.LatchAppGraph
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Exposes the shared engine's typed [ConnectionStatus] and session latch state
 * directly to the UI layer.
 */
class WiFiStatusViewModel(application: Application) : AndroidViewModel(application) {
    val connectionStatus: StateFlow<ConnectionStatus> = LatchAppGraph.engine.status

    val isConnected: StateFlow<Boolean> = LatchAppGraph.sessions.liveStatus
        .map { it != null }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LatchAppGraph.sessions.liveStatus.value != null
        )
}
