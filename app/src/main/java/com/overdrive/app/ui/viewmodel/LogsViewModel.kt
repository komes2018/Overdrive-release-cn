package com.overdrive.app.ui.viewmodel

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.overdrive.app.ui.model.LogEntry
import com.overdrive.app.ui.model.LogLevel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ViewModel for logs panel state.
 * OPT-08: Uses ArrayDeque (O(1) trim), hasActiveObservers() gate, onActive() flush,
 * and 200 ms coalesced posting so high-frequency log bursts don't copy/filter 500 entries on every line.
 */
class LogsViewModel : ViewModel() {

    companion object {
        private const val MAX_LOGS = 500
        private const val POST_THROTTLE_MS = 200L
    }

    private inner class ActivePublishLiveData(initial: List<LogEntry>) : MutableLiveData<List<LogEntry>>(initial) {
        override fun onActive() {
            super.onActive()
            publishNow()
        }
    }

    private val _logs: MutableLiveData<List<LogEntry>> = ActivePublishLiveData(emptyList())
    val logs: LiveData<List<LogEntry>> = _logs

    private val _filter = MutableLiveData<String?>(null)
    val filter: LiveData<String?> = _filter

    private val _filteredLogs: MutableLiveData<List<LogEntry>> = ActivePublishLiveData(emptyList())
    val filteredLogs: LiveData<List<LogEntry>> = _filteredLogs

    private val allLogs = ArrayDeque<LogEntry>(MAX_LOGS + 1)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val publishScheduled = AtomicBoolean(false)
    private val publishRunnable = Runnable {
        publishScheduled.set(false)
        publishNow()
    }

    fun addLog(tag: String, message: String, level: LogLevel = LogLevel.INFO) {
        val entry = LogEntry(
            timestamp = System.currentTimeMillis(),
            tag = tag,
            message = message,
            level = level
        )

        synchronized(allLogs) {
            allLogs.addLast(entry)
            while (allLogs.size > MAX_LOGS) {
                allLogs.removeFirst()
            }
        }

        if (_logs.hasActiveObservers() || _filteredLogs.hasActiveObservers()) {
            schedulePublish()
        }
    }

    fun debug(tag: String, message: String) = addLog(tag, message, LogLevel.DEBUG)
    fun info(tag: String, message: String) = addLog(tag, message, LogLevel.INFO)
    fun warn(tag: String, message: String) = addLog(tag, message, LogLevel.WARN)
    fun error(tag: String, message: String) = addLog(tag, message, LogLevel.ERROR)

    fun clearLogs() {
        mainHandler.removeCallbacks(publishRunnable)
        publishScheduled.set(false)
        synchronized(allLogs) {
            allLogs.clear()
        }
        _logs.postValue(emptyList())
        _filteredLogs.postValue(emptyList())
    }

    fun setFilter(component: String?) {
        _filter.value = component
        publishNow()
    }

    private fun schedulePublish() {
        if (!publishScheduled.compareAndSet(false, true)) return
        mainHandler.postDelayed(publishRunnable, POST_THROTTLE_MS)
    }

    private fun publishNow() {
        val currentFilter = _filter.value
        val snapshot: List<LogEntry>
        synchronized(allLogs) {
            snapshot = allLogs.toList()
        }
        val filtered = if (currentFilter.isNullOrBlank()) {
            snapshot
        } else {
            snapshot.filter { it.tag.contains(currentFilter, ignoreCase = true) }
        }
        _logs.postValue(snapshot)
        _filteredLogs.postValue(filtered)
    }

    fun getAvailableTags(): List<String> {
        return synchronized(allLogs) {
            allLogs.map { it.tag }.distinct().sorted()
        }
    }

    override fun onCleared() {
        mainHandler.removeCallbacks(publishRunnable)
        publishScheduled.set(false)
        super.onCleared()
    }
}
