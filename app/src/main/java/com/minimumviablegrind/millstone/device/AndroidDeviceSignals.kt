package com.minimumviablegrind.millstone.device

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DndMode
import com.minimumviablegrind.millstone.domain.NetworkKind
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

internal class AndroidDeviceSignals(
    private val context: Context,
    private val report: (String) -> Unit,
) : DeviceSignals {
    private val networkRegistered = MutableStateFlow<Boolean?>(null)
    val observesNetwork = networkRegistered.asStateFlow()

    override fun observe() = callbackFlow {
        fun emit(signal: DeviceSignal) {
            val reading = ClockReading(Instant.now(), ZoneId.systemDefault(), SystemClock.elapsedRealtime(), null)
            val result = trySend(TimedDeviceSignal(signal, reading))
            if (result.isFailure && !result.isClosed) report("Skipped a device signal because the observation buffer is full")
        }

        val notifications = context.getSystemService(NotificationManager::class.java)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val powerManager = context.getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED ->
                        emit(DeviceSignal.Dnd(notifications.dnd(), baseline = true))
                    NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED ->
                        emit(DeviceSignal.Dnd(notifications.dnd()))
                    Intent.ACTION_BATTERY_CHANGED ->
                        if (!isInitialStickyBroadcast) intent.powerState()?.let { emit(DeviceSignal.Power(it)) }
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                        val plugged = intent.action == Intent.ACTION_POWER_CONNECTED
                        val state = batterySnapshot()?.powerState()
                        if (state?.plugged == plugged) emit(DeviceSignal.Power(state))
                    }
                    Intent.ACTION_SCREEN_OFF -> emit(DeviceSignal.ScreenOff)
                    Intent.ACTION_USER_PRESENT -> {
                        if (keyguard?.isDeviceLocked == false && powerManager?.isInteractive == true) {
                            emit(DeviceSignal.UserPresent)
                        }
                    }
                }
            }
        }

        val received = try {
            val filter = IntentFilter().apply {
                addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            val sticky = context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            emit(DeviceSignal.Dnd(notifications.dnd(), baseline = true))
            sticky?.powerState()?.let { emit(DeviceSignal.Power(it, baseline = true)) }
            true
        } catch (_: SecurityException) {
            report("System broadcast observation unavailable")
            false
        }

        var currentNetwork: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { currentNetwork = network }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network == currentNetwork) emit(DeviceSignal.Network(capabilities.kind()))
            }

            override fun onLost(network: Network) {
                if (network == currentNetwork) {
                    currentNetwork = null
                    emit(DeviceSignal.Network(NetworkKind.Offline))
                }
            }
        }
        val registered = if (connectivity == null) false else try {
            val initial = connectivity.activeNetwork
            val initialKind = if (initial == null) NetworkKind.Offline
                else connectivity.getNetworkCapabilities(initial)?.kind()
            initialKind?.let { emit(DeviceSignal.Network(it, baseline = true)) }
            connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            true
        } catch (_: RuntimeException) {
            report("Default network observation unavailable")
            false
        }
        networkRegistered.value = registered
        awaitClose {
            try {
                if (registered) connectivity?.unregisterNetworkCallback(callback)
            } finally {
                try {
                    if (received) context.unregisterReceiver(receiver)
                } finally {
                    networkRegistered.value = false
                }
            }
        }
    }.buffer(128).flowOn(Dispatchers.Main.immediate)

    private fun batterySnapshot(): Intent? = try {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    } catch (_: SecurityException) {
        null
    }

    private fun Intent.powerState(): PowerState? {
        val plugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        val status = getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        if (plugged < 0 || status == BatteryManager.BATTERY_STATUS_UNKNOWN) return null
        return PowerState(status == BatteryManager.BATTERY_STATUS_CHARGING, plugged != 0)
    }

    private fun NotificationManager?.dnd(): DndMode? {
        if (this == null) return null
        return try {
            if (!isNotificationPolicyAccessGranted) return null
            when (currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> DndMode.Off
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> DndMode.Priority
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> DndMode.Alarms
                NotificationManager.INTERRUPTION_FILTER_NONE -> DndMode.TotalSilence
                else -> null
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun NetworkCapabilities.kind(): NetworkKind = when {
        !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NetworkKind.Offline
        hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkKind.Other
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.Wifi
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkKind.Cellular
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.Ethernet
        else -> NetworkKind.Other
    }
}
