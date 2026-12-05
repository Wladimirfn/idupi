package com.idupi.app.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.health.meals.HealthMealCenter
import com.idupi.app.data.health.meals.HealthMealDaySummary
import com.idupi.app.data.health.meals.HealthMealEntry
import com.idupi.app.data.health.meals.HealthMeals
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** State of the "Comidas" section (task D2). */
data class HealthMealsState(
    val isLoading: Boolean = true,
    val entries: List<HealthMealEntry> = emptyList(),
    val daySummary: HealthMealDaySummary = HealthMealDaySummary(0, null, null),
    /** The just-added entry is being estimated by the PC agent. */
    val estimatingIds: Set<String> = emptySet(),
    val message: String? = null,
)

/**
 * "Comidas" section of Salud (task D2): the local food log plus the optional
 * PC estimate. The entry is persisted first, so an unreachable PC only leaves
 * it without an estimate and the owner can retry with "Estimar luego".
 *
 * Food text, photo paths and estimates never reach a log line.
 */
class HealthMealsViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(HealthMealsState())
    val state: StateFlow<HealthMealsState> = _state.asStateFlow()

    private val zone: ZoneId = ZoneId.systemDefault()

    init {
        refresh()
    }

    fun refresh() {
        val todayKey = todayKey()
        val entries = HealthMeals.today(HealthMealCenter.load(), todayKey, zone)
        _state.update {
            it.copy(
                isLoading = false,
                entries = entries,
                daySummary = HealthMeals.daySummary(
                    HealthMealCenter.load(),
                    todayKey,
                    zone,
                ),
            )
        }
    }

    fun addMeal(text: String, photoPath: String?) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val entry = HealthMealCenter.add(clean, photoPath) ?: return
        refresh()
        estimate(entry.id, automatic = true)
    }

    /** "Estimar luego": retries the estimate for one saved entry. */
    fun estimate(id: String) = estimate(id, automatic = false)

    private fun estimate(id: String, automatic: Boolean) {
        val entry = HealthMealCenter.load().firstOrNull { it.id == id } ?: return
        if (entry.estimate != null) return
        _state.update {
            it.copy(
                estimatingIds = it.estimatingIds + id,
                message = if (automatic) MESSAGE_ESTIMATING else null,
            )
        }
        viewModelScope.launch {
            val estimate = try {
                HealthMealCenter.estimate(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "meal estimate failed: ${e.javaClass.simpleName}")
                null
            }
            _state.update {
                it.copy(
                    estimatingIds = it.estimatingIds - id,
                    message = if (estimate == null) MESSAGE_ESTIMATE_UNAVAILABLE else null,
                )
            }
            refresh()
        }
    }

    fun removeEntry(id: String) {
        val entry = HealthMealCenter.load().firstOrNull { it.id == id } ?: return
        HealthMealCenter.remove(entry)
        refresh()
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    private fun todayKey(): String =
        Instant.now().atZone(zone).toLocalDate().toString()

    companion object {
        private const val TAG = "HealthMealsVM"

        const val MESSAGE_ESTIMATING = "Estimando la comida con la PC…"
        const val MESSAGE_ESTIMATE_UNAVAILABLE =
            "Comida guardada. No se pudo estimar; puedes usar Estimar luego."
    }
}
