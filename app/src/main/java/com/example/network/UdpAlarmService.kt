package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets

sealed class NetworkEvent {
    object SyncRequested : NetworkEvent()
    data class AlarmReceived(val id: String, val hour: Int, val minute: Int, val label: String, val isActive: Boolean) : NetworkEvent()
    data class DeleteReceived(val id: String) : NetworkEvent()
    data class RingReceived(val id: String) : NetworkEvent()
    data class StopReceived(val id: String) : NetworkEvent()
}

class UdpAlarmService(private val context: Context) {
    private val PORT = 8888
    private var socket: DatagramSocket? = null
    private var isListening = false

    private val _events = MutableSharedFlow<NetworkEvent>()
    val events: SharedFlow<NetworkEvent> = _events.asSharedFlow()

    suspend fun startListening() {
        withContext(Dispatchers.IO) {
            try {
                socket = DatagramSocket(PORT)
                socket?.broadcast = true
                isListening = true
                
                val buffer = ByteArray(1024)
                while (isListening) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket?.receive(packet)
                    val message = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                    handleMessage(message)
                }
            } catch (e: Exception) {
                Log.e("UdpAlarmService", "Error listening: ${e.message}")
            }
        }
    }

    fun stopListening() {
        isListening = false
        socket?.close()
        socket = null
    }

    private suspend fun handleMessage(message: String) {
        val parts = message.split("|")
        if (parts.isEmpty()) return
        
        when (parts[0]) {
            "SYNC_REQ" -> _events.emit(NetworkEvent.SyncRequested)
            "ALARM" -> {
                if (parts.size >= 6) {
                    _events.emit(
                        NetworkEvent.AlarmReceived(
                            id = parts[1],
                            hour = parts[2].toIntOrNull() ?: 0,
                            minute = parts[3].toIntOrNull() ?: 0,
                            label = parts[4],
                            isActive = parts[5].toBooleanStrictOrNull() ?: true
                        )
                    )
                }
            }
            "DELETE" -> {
                if (parts.size >= 2) _events.emit(NetworkEvent.DeleteReceived(id = parts[1]))
            }
            "RING" -> {
                if (parts.size >= 2) _events.emit(NetworkEvent.RingReceived(id = parts[1]))
            }
            "STOP" -> {
                if (parts.size >= 2) _events.emit(NetworkEvent.StopReceived(id = parts[1]))
            }
        }
    }

    suspend fun broadcastMessage(message: String) {
        withContext(Dispatchers.IO) {
            try {
                val broadcastAddress = getBroadcastAddress()
                if (broadcastAddress != null) {
                    val sendSocket = DatagramSocket()
                    sendSocket.broadcast = true
                    val data = message.toByteArray(StandardCharsets.UTF_8)
                    val packet = DatagramPacket(data, data.size, broadcastAddress, PORT)
                    sendSocket.send(packet)
                    sendSocket.close()
                }
            } catch (e: Exception) {
                Log.e("UdpAlarmService", "Error broadcasting: ${e.message}")
            }
        }
    }

    private fun getBroadcastAddress(): InetAddress? {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val dhcp = wifiManager.dhcpInfo
        if (dhcp == null) return null
        
        val broadcast = (dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv()
        val quads = ByteArray(4)
        for (k in 0..3) {
            quads[k] = ((broadcast shr k * 8) and 0xFF).toByte()
        }
        return InetAddress.getByAddress(quads)
    }
}
