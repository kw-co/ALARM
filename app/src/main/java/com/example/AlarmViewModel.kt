package com.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AlarmEntity
import com.example.data.AlarmRepository
import com.example.data.AppDatabase
import com.example.network.NetworkEvent
import com.example.network.UdpAlarmService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar

class AlarmViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: AlarmRepository
    private val udpService: UdpAlarmService

    val allAlarms: StateFlow<List<AlarmEntity>>

    private val _ringingAlarm = MutableStateFlow<AlarmEntity?>(null)
    val ringingAlarm: StateFlow<AlarmEntity?> = _ringingAlarm.asStateFlow()

    private var timeCheckJob: Job? = null
    private val firedAlarmsThisMinute = mutableSetOf<String>()
    private var lastCheckedMinute = -1

    init {
        val database = AppDatabase.getDatabase(application)
        repository = AlarmRepository(database.alarmDao())
        
        allAlarms = repository.allAlarms.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        udpService = UdpAlarmService(application)
        
        viewModelScope.launch {
            launch {
                udpService.events.collect { event ->
                    handleNetworkEvent(event)
                }
            }
            
            // Start UDP listener
            launch {
                udpService.startListening()
            }
            
            // Broadcast a sync request when starting
            delay(1000)
            udpService.broadcastMessage("SYNC_REQ")
            
            // Start time checker
            startTimeChecker()
        }
    }

    private fun startTimeChecker() {
        timeCheckJob?.cancel()
        timeCheckJob = viewModelScope.launch {
            while (true) {
                checkAlarms()
                delay(1000) // Check every second
            }
        }
    }

    private fun checkAlarms() {
        val calendar = Calendar.getInstance()
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        val currentMinute = calendar.get(Calendar.MINUTE)

        if (currentMinute != lastCheckedMinute) {
            firedAlarmsThisMinute.clear()
            lastCheckedMinute = currentMinute
        }

        val alarms = allAlarms.value
        for (alarm in alarms) {
            if (alarm.isActive && alarm.hour == currentHour && alarm.minute == currentMinute) {
                if (!firedAlarmsThisMinute.contains(alarm.id)) {
                    firedAlarmsThisMinute.add(alarm.id)
                    // Ring the alarm!
                    _ringingAlarm.value = alarm
                    
                    // Broadcast ringing event to others so they also ring if they missed the time check
                    viewModelScope.launch {
                        udpService.broadcastMessage("RING|${alarm.id}")
                    }
                }
            }
        }
    }

    private suspend fun handleNetworkEvent(event: NetworkEvent) {
        when (event) {
            is NetworkEvent.SyncRequested -> {
                // Send all local active alarms
                val alarms = repository.getAllAlarmsSync()
                for (alarm in alarms) {
                    udpService.broadcastMessage("ALARM|${alarm.id}|${alarm.hour}|${alarm.minute}|${alarm.label}|${alarm.isActive}")
                }
            }
            is NetworkEvent.AlarmReceived -> {
                val alarm = AlarmEntity(event.id, event.hour, event.minute, event.label, event.isActive)
                repository.insert(alarm)
            }
            is NetworkEvent.DeleteReceived -> {
                repository.deleteById(event.id)
                if (_ringingAlarm.value?.id == event.id) {
                    _ringingAlarm.value = null
                }
            }
            is NetworkEvent.RingReceived -> {
                val alarm = allAlarms.value.find { it.id == event.id }
                if (alarm != null && _ringingAlarm.value?.id != event.id) {
                    _ringingAlarm.value = alarm
                }
            }
            is NetworkEvent.StopReceived -> {
                val alarm = allAlarms.value.find { it.id == event.id }
                if (alarm != null) {
                    // Turn off locally
                    repository.insert(alarm.copy(isActive = false))
                }
                if (_ringingAlarm.value?.id == event.id) {
                    _ringingAlarm.value = null
                }
            }
        }
    }

    fun addAlarm(hour: Int, minute: Int, label: String) {
        val alarm = AlarmEntity(hour = hour, minute = minute, label = label)
        viewModelScope.launch {
            repository.insert(alarm)
            udpService.broadcastMessage("ALARM|${alarm.id}|${alarm.hour}|${alarm.minute}|${alarm.label}|${alarm.isActive}")
        }
    }

    fun toggleAlarm(alarm: AlarmEntity) {
        val updated = alarm.copy(isActive = !alarm.isActive)
        viewModelScope.launch {
            repository.insert(updated)
            udpService.broadcastMessage("ALARM|${updated.id}|${updated.hour}|${updated.minute}|${updated.label}|${updated.isActive}")
        }
    }

    fun deleteAlarm(alarm: AlarmEntity) {
        viewModelScope.launch {
            repository.deleteById(alarm.id)
            udpService.broadcastMessage("DELETE|${alarm.id}")
        }
    }

    fun stopRinging() {
        val currentRing = _ringingAlarm.value
        if (currentRing != null) {
            viewModelScope.launch {
                val updated = currentRing.copy(isActive = false)
                repository.insert(updated)
                _ringingAlarm.value = null
                udpService.broadcastMessage("STOP|${currentRing.id}")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        udpService.stopListening()
    }
}
