package com.example.data.ai

import com.example.data.model.ApiKeyEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.ArrayDeque

data class EngineSlot(
    val apiKeyEntry: ApiKeyEntry,
    val model: String
) {
    val slotId: String get() = "${apiKeyEntry.id}::$model"
}

data class PoolTelemetry(
    val totalSlots: Int = 0,
    val activeSlots: Int = 0,
    val coolingDownSlots: Int = 0,
    val rateLimitedSlots: Int = 0,
    val lastSuccessMeta: AiExecutionMeta? = null,
    val lastError: String? = null
)

sealed class SlotAcquireResult {
    data class Acquired(val slot: EngineSlot) : SlotAcquireResult()
    data class Wait(val delayMs: Long) : SlotAcquireResult()
}

/**
 * Thread-safe sliding-window RPM limiter and 15-second error cooldown tracker per (key, model) slot.
 * Enforces max [maxStartsPerMinute] request starts in any 60,000ms window per slot.
 */
class EngineRateTracker(
    private val maxStartsPerMinute: Int = DEFAULT_MAX_RPM_PER_SLOT,
    private val errorCooldownMs: Long = DEFAULT_ERROR_COOLDOWN_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private class SlotState {
        val recentStartTimestamps = ArrayDeque<Long>()
        var inFlightCount: Int = 0
        var cooldownUntilMs: Long = 0L
        var lastUsedAtMs: Long = 0L
    }

    private val states = mutableMapOf<String, SlotState>()
    private val lock = Any()

    fun tryAcquire(slots: List<EngineSlot>): SlotAcquireResult = synchronized(lock) {
        if (slots.isEmpty()) return SlotAcquireResult.Wait(15_000L)
        val now = timeProvider()

        var bestSlot: EngineSlot? = null
        var bestScore = Long.MAX_VALUE
        var minWaitMs = Long.MAX_VALUE

        for (slot in slots) {
            val state = states.getOrPut(slot.slotId) { SlotState() }
            pruneOldStarts(state, now)

            if (state.inFlightCount >= 1) {
                minWaitMs = minOf(minWaitMs, 400L)
                continue
            }

            if (now < state.cooldownUntilMs) {
                val rem = (state.cooldownUntilMs - now).coerceAtLeast(250L)
                minWaitMs = minOf(minWaitMs, rem)
                continue
            }

            if (state.recentStartTimestamps.size >= maxStartsPerMinute) {
                val oldest = state.recentStartTimestamps.peekFirst() ?: now
                val rem = ((oldest + 60_000L) - now).coerceAtLeast(250L)
                minWaitMs = minOf(minWaitMs, rem)
                continue
            }

            // Prefer least recently used & fewest recent starts to distribute load evenly across keys & models
            val score = (state.recentStartTimestamps.size.toLong() * 1_000_000_000L) + state.lastUsedAtMs
            if (score < bestScore) {
                bestScore = score
                bestSlot = slot
            }
        }

        return if (bestSlot != null) {
            val state = states.getOrPut(bestSlot.slotId) { SlotState() }
            state.recentStartTimestamps.addLast(now)
            state.inFlightCount += 1
            state.lastUsedAtMs = now
            SlotAcquireResult.Acquired(bestSlot)
        } else {
            SlotAcquireResult.Wait(minWaitMs.coerceIn(250L, errorCooldownMs))
        }
    }

    fun releaseSuccess(slot: EngineSlot) = synchronized(lock) {
        val state = states[slot.slotId] ?: return
        state.inFlightCount = (state.inFlightCount - 1).coerceAtLeast(0)
        state.cooldownUntilMs = 0L
    }

    fun releaseError(slot: EngineSlot) = synchronized(lock) {
        val state = states.getOrPut(slot.slotId) { SlotState() }
        state.inFlightCount = (state.inFlightCount - 1).coerceAtLeast(0)
        state.cooldownUntilMs = timeProvider() + errorCooldownMs
    }

    fun snapshotTelemetry(
        slots: List<EngineSlot>,
        lastSuccessMeta: AiExecutionMeta? = null,
        lastError: String? = null
    ): PoolTelemetry = synchronized(lock) {
        val now = timeProvider()
        var active = 0
        var cooling = 0
        var rateLimited = 0
        for (slot in slots) {
            val state = states[slot.slotId] ?: continue
            pruneOldStarts(state, now)
            if (state.inFlightCount > 0) active++
            if (now < state.cooldownUntilMs) cooling++
            if (state.recentStartTimestamps.size >= maxStartsPerMinute) rateLimited++
        }
        PoolTelemetry(
            totalSlots = slots.size,
            activeSlots = active,
            coolingDownSlots = cooling,
            rateLimitedSlots = rateLimited,
            lastSuccessMeta = lastSuccessMeta,
            lastError = lastError
        )
    }

    private fun pruneOldStarts(state: SlotState, nowMs: Long) {
        val cutoff = nowMs - 60_000L
        while (state.recentStartTimestamps.isNotEmpty() && state.recentStartTimestamps.peekFirst() <= cutoff) {
            state.recentStartTimestamps.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_MAX_RPM_PER_SLOT = 3
        const val DEFAULT_ERROR_COOLDOWN_MS = 15_000L
    }
}

object AiConcurrencyScheduler {

    /**
     * Builds the pool of all enabled API keys paired with top 2 models for the task.
     */
    fun buildEngineSlots(
        apiKeys: List<ApiKeyEntry>,
        configuredModels: List<String>
    ): List<EngineSlot> {
        val activeKeys = apiKeys.filter { it.enabled && it.key.isNotBlank() }
        val topTwoModels = configuredModels
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(2)
        if (activeKeys.isEmpty() || topTwoModels.isEmpty()) return emptyList()

        return buildList {
            for (model in topTwoModels) {
                for (key in activeKeys) {
                    add(EngineSlot(apiKeyEntry = key, model = model))
                }
            }
        }
    }

    /**
     * Runs a dynamic set of items concurrently across all available [slots], enforcing 3 starts/min
     * per slot and automatic 15s cooldown + indefinite retry on any error until all items complete
     * or the caller's coroutine scope is cancelled.
     */
    suspend fun <T> runConcurrentQueue(
        slotsProvider: () -> List<EngineSlot>,
        rateTracker: EngineRateTracker,
        pendingQueue: ArrayDeque<T>,
        queueMutex: Mutex,
        noMoreItems: () -> Boolean,
        telemetryFlow: MutableStateFlow<PoolTelemetry>? = null,
        executeItem: suspend (item: T, slot: EngineSlot) -> Result<AiExecutionMeta?>,
        onItemSuccess: suspend (item: T, meta: AiExecutionMeta?) -> Unit,
        onItemError: suspend (item: T, slot: EngineSlot, errorMessage: String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val workers = mutableSetOf<Job>()
        val workerLock = Mutex()
        var lastSuccess: AiExecutionMeta? = null
        var lastErr: String? = null

        fun updateTelemetry(slots: List<EngineSlot>) {
            telemetryFlow?.value = rateTracker.snapshotTelemetry(
                slots = slots,
                lastSuccessMeta = lastSuccess,
                lastError = lastErr
            )
        }

        while (isActive) {
            val slots = slotsProvider()
            if (slots.isEmpty()) {
                val hasPending = queueMutex.withLock { pendingQueue.isNotEmpty() }
                if (hasPending) {
                    lastErr = "هیچ کلید یا مدل فعالی تنظیم نشده است."
                    updateTelemetry(emptyList())
                    delay(1000L)
                    continue
                }
            }

            val nextItem: T? = queueMutex.withLock {
                if (pendingQueue.isNotEmpty()) pendingQueue.peekFirst() else null
            }

            if (nextItem == null) {
                val activeCount = workerLock.withLock { workers.size }
                updateTelemetry(slots)
                if (noMoreItems() && activeCount == 0) {
                    break
                }
                delay(200L)
                continue
            }

            when (val acq = rateTracker.tryAcquire(slots)) {
                is SlotAcquireResult.Acquired -> {
                    val popped: T? = queueMutex.withLock {
                        if (pendingQueue.isNotEmpty()) pendingQueue.removeFirst() else null
                    }
                    if (popped == null) {
                        rateTracker.releaseSuccess(acq.slot)
                        continue
                    }

                    lateinit var job: Job
                    job = launch(Dispatchers.IO) {
                        try {
                            val res = executeItem(popped, acq.slot)
                            if (res.isSuccess) {
                                rateTracker.releaseSuccess(acq.slot)
                                val meta = res.getOrNull()
                                if (meta != null) lastSuccess = meta
                                onItemSuccess(popped, meta)
                            } else {
                                val msg = res.exceptionOrNull()?.localizedMessage ?: "Engine error"
                                rateTracker.releaseError(acq.slot)
                                lastErr = msg
                                onItemError(popped, acq.slot, msg)
                                queueMutex.withLock {
                                    pendingQueue.addFirst(popped)
                                }
                            }
                        } catch (ce: CancellationException) {
                            rateTracker.releaseSuccess(acq.slot)
                            throw ce
                        } catch (ex: Exception) {
                            val msg = ex.localizedMessage ?: "Unexpected error"
                            rateTracker.releaseError(acq.slot)
                            lastErr = msg
                            onItemError(popped, acq.slot, msg)
                            queueMutex.withLock {
                                pendingQueue.addFirst(popped)
                            }
                        } finally {
                            workerLock.withLock { workers.remove(job) }
                            updateTelemetry(slotsProvider())
                        }
                    }
                    workerLock.withLock { workers.add(job) }
                    updateTelemetry(slots)
                }
                is SlotAcquireResult.Wait -> {
                    updateTelemetry(slots)
                    delay(minOf(acq.delayMs, 800L))
                }
            }
        }
    }
}
