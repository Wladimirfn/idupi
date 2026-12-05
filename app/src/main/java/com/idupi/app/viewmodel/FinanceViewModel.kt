package com.idupi.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.finance.FinanceCategory
import com.idupi.app.data.finance.FinanceCategoryTotal
import com.idupi.app.data.finance.FinanceInsight
import com.idupi.app.data.finance.FinanceInsightsPolicy
import com.idupi.app.data.finance.FinanceLedger
import com.idupi.app.data.finance.FinanceLedgerPolicy
import com.idupi.app.data.finance.FinanceLedgerProvider
import com.idupi.app.data.finance.FinanceLedgerRepository
import com.idupi.app.data.finance.FinanceMonth
import com.idupi.app.data.finance.FinanceMonthSummary
import com.idupi.app.data.finance.FinanceTransaction
import com.idupi.app.data.finance.FinanceTransactionKind
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId

/** Everything the Finanzas screen renders for one month (finance ledger T4). */
data class FinanceUiState(
    val isLoading: Boolean = true,
    val month: FinanceMonth = FinanceMonth(2000, 1),
    val monthLabel: String = "",
    val summary: FinanceMonthSummary = FinanceMonthSummary(),
    val categories: List<FinanceCategoryTotal> = emptyList(),
    val transactions: List<FinanceTransaction> = emptyList(),
    val insights: List<FinanceInsight> = emptyList(),
    /** "Finanzas desde notificaciones"; a hint invites the owner to Ajustes. */
    val financeEnabled: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Finanzas screen state (finance ledger T4).
 *
 * All rules live in the pure `data.finance` policies; this class only selects
 * the month, calls the repository and projects the values the screen renders.
 * The repository and clock are injected so the flow can be exercised without
 * Android, and the settings flow only drives the "activar en Ajustes" hint.
 */
class FinanceViewModel(
    private val repository: FinanceLedgerRepository = FinanceLedgerProvider.get(),
    private val settings: SettingsRepository = SettingsProvider.repository,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _state = MutableStateFlow(
        FinanceUiState(month = FinanceMonth.current(zone, nowMillis())),
    )
    val state: StateFlow<FinanceUiState> = _state.asStateFlow()

    private var ledger: FinanceLedger = FinanceLedger()
    private var selectedMonth: FinanceMonth = FinanceMonth.current(zone, nowMillis())
    private var loaded = false

    init {
        viewModelScope.launch {
            try {
                settings.financeSettings.collect { finance ->
                    _state.update { it.copy(financeEnabled = finance.enabled) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The hint is cosmetic; the ledger still works without it.
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                ledger = repository.snapshot()
                loaded = true
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "No se pudo leer el registro de finanzas.",
                    )
                }
            }
        }
    }

    fun previousMonth() {
        selectedMonth = selectedMonth.shift(-1)
        rebuild()
    }

    fun nextMonth() {
        selectedMonth = selectedMonth.shift(1)
        rebuild()
    }

    fun addManual(
        kind: FinanceTransactionKind,
        amountClp: Long,
        merchant: String,
        category: FinanceCategory?,
    ) {
        if (amountClp <= 0) return
        viewModelScope.launch {
            try {
                repository.addManual(
                    kind = kind,
                    amountClp = amountClp,
                    merchant = merchant,
                    category = category,
                )
                ledger = repository.snapshot()
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showError("No se pudo guardar el movimiento.")
            }
        }
    }

    fun updateCategory(id: String, category: FinanceCategory, applyToMerchant: Boolean) {
        viewModelScope.launch {
            try {
                repository.updateCategory(id, category, applyToMerchant)
                ledger = repository.snapshot()
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showError("No se pudo cambiar la categoría.")
            }
        }
    }

    fun updateAmount(id: String, amountClp: Long) {
        if (amountClp <= 0) return
        viewModelScope.launch {
            try {
                repository.updateAmount(id, amountClp)
                ledger = repository.snapshot()
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showError("No se pudo corregir el monto.")
            }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            try {
                repository.delete(id)
                ledger = repository.snapshot()
                rebuild()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showError("No se pudo eliminar el movimiento.")
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    private fun rebuild() {
        val history = (0L..SALARY_HISTORY_MONTHS).map { offset ->
            val month = selectedMonth.shift(-offset)
            ledger.transactions.filter { month.contains(it.postedAtMillis, zone) }
        }
        val current = history.firstOrNull().orEmpty()
        val previous = history.getOrNull(1).orEmpty()
        val insights = FinanceInsightsPolicy.insights(
            FinanceInsightsPolicy.Input(
                current = current,
                previous = previous,
                history = history,
            ),
        )
        _state.update {
            it.copy(
                isLoading = !loaded,
                month = selectedMonth,
                monthLabel = selectedMonth.label(),
                summary = FinanceLedgerPolicy.summary(current),
                categories = FinanceLedgerPolicy.categoryTotals(current),
                transactions = FinanceLedgerPolicy.sortedForList(current),
                insights = insights,
            )
        }
    }

    private fun showError(message: String) {
        _state.update { it.copy(errorMessage = message) }
    }

    private companion object {
        /** Salary detection looks this many months back, including this one. */
        const val SALARY_HISTORY_MONTHS = 5L
    }
}
