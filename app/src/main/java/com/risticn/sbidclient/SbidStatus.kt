package com.risticn.sbidclient

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// Current device status, written by HeartbeatService, displayed by MainActivity
data class SbidState(
    val text: String = "Checking registration...",
    val color: Long = 0xFF888888,
    val lastHeartbeat: String = "Never",
    val nobetRestricted: Boolean = false
)

object SbidStatus {

    private val _state = MutableStateFlow(SbidState())

    val state: StateFlow<SbidState> = _state.asStateFlow()

    fun set(text: String, color: Long) {
        _state.update {
            it.copy(text = text, color = color)
        }
    }

    fun heartbeatSucceeded(text: String, color: Long, time: String) {
        _state.update {
            it.copy(text = text, color = color, lastHeartbeat = time)
        }
    }

    fun setNobetRestriction(active: Boolean) {
        _state.update {
            it.copy(nobetRestricted = active)
        }
    }
}