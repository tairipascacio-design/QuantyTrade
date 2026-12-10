package com.example.execution

import com.example.core.OrphanCleanReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Layer 5: Book Hygiene Garbage Collector.
 * Runs every 30 seconds to verify all open reduceOnly/limit orders and cancel orphans whose
 * parent position no longer exists.
 */
class OrphanCleaner(
    private val orderRouter: OrderRouter,
    private val onLog: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var totalCleanedCount = 0

    private val _report = MutableStateFlow(OrphanCleanReport())
    val report: StateFlow<OrphanCleanReport> = _report.asStateFlow()

    fun start() {
        job?.cancel()
        job = scope.launch {
            var countdown = INTERVAL_SECONDS
            while (isActive) {
                delay(1000L)
                countdown--
                if (countdown <= 0) {
                    runSweepNow()
                    countdown = INTERVAL_SECONDS
                } else {
                    _report.value = _report.value.copy(
                        openReduceOnlyCount = orderRouter.pendingOrders.value.count { it.reduceOnly },
                        nextRunInSec = countdown
                    )
                }
            }
        }
    }

    fun runSweepNow(): Int {
        val activeIds = orderRouter.positions.value.map { it.id }.toSet()
        val cleaned = orderRouter.removeOrphanOrders(activeIds)
        totalCleanedCount += cleaned
        val openReduceOnly = orderRouter.pendingOrders.value.count { it.reduceOnly }
        _report.value = OrphanCleanReport(
            lastRunMs = System.currentTimeMillis(),
            totalCleaned = totalCleanedCount,
            openReduceOnlyCount = openReduceOnly,
            nextRunInSec = INTERVAL_SECONDS
        )
        if (cleaned > 0) {
            onLog("Higiene de Libro: $cleaned órdenes huérfanas canceladas al instante.")
        }
        return cleaned
    }

    fun stop() {
        job?.cancel()
    }

    companion object {
        const val INTERVAL_SECONDS = 30
    }
}
