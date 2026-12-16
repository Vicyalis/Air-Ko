package me.rerere.rikkahub.agentcontrol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the agent's mouse pointer is, in normalized [0,1] coordinates of its target display.
 * The virtual-screen preview and the accessibility overlay both draw from this; neither
 * changes touch dispatch. Targets: "main" (physical display) or "virtual".
 */
object AgentPointer {
    data class State(
        val visible: Boolean = false,
        val x: Float = 0.5f,
        val y: Float = 0.5f,
        val target: String = "main",
        val label: String? = null,
        val updatedAt: Long = 0L,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun showMain(x: Float, y: Float, screenWidth: Int, screenHeight: Int, label: String? = null) {
        if (screenWidth <= 0 || screenHeight <= 0) return
        _state.value = State(
            visible = true,
            x = (x / screenWidth).coerceIn(0f, 1f),
            y = (y / screenHeight).coerceIn(0f, 1f),
            target = "main",
            label = label,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun showVirtual(x: Float, y: Float, screenWidth: Int, screenHeight: Int, label: String? = null) {
        if (screenWidth <= 0 || screenHeight <= 0) return
        _state.value = State(
            visible = true,
            x = (x / screenWidth).coerceIn(0f, 1f),
            y = (y / screenHeight).coerceIn(0f, 1f),
            target = "virtual",
            label = label,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun hide() {
        _state.value = _state.value.copy(visible = false, label = null, updatedAt = System.currentTimeMillis())
    }
}
