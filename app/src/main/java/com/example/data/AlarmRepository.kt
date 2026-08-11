package com.example.data

import kotlinx.coroutines.flow.Flow

class AlarmRepository(private val alarmDao: AlarmDao) {
    val allAlarms: Flow<List<AlarmEntity>> = alarmDao.getAllAlarms()

    suspend fun getAllAlarmsSync(): List<AlarmEntity> = alarmDao.getAllAlarmsSync()

    suspend fun insert(alarm: AlarmEntity) {
        alarmDao.insertAlarm(alarm)
    }

    suspend fun deleteById(id: String) {
        alarmDao.deleteAlarmById(id)
    }
}
