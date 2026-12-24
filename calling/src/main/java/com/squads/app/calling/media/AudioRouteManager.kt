package com.squads.app.calling.media

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class AudioRoute(
    val displayName: String,
) {
    EARPIECE("Phone"),
    SPEAKER("Speaker"),
    BLUETOOTH("Bluetooth"),
    WIRED("Headset"),
}

@Singleton
class AudioRouteManager
    @Inject
    constructor(
        @param:ApplicationContext context: Context,
    ) {
        private val audioManager = context.getSystemService(AudioManager::class.java)
        private val powerManager = context.getSystemService(PowerManager::class.java)
        private val sensorManager = context.getSystemService(SensorManager::class.java)
        private var proximityWakeLock: PowerManager.WakeLock? = null
        private var proximitySensorRegistered = false
        private var focusRequest: AudioFocusRequest? = null
        private var previousMode: Int = AudioManager.MODE_NORMAL
        private var active = false
        private var defaultSpeakerOnFallback = false
        private var deviceCallbackRegistered = false

        private val _availableRoutes = MutableStateFlow(listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER))
        val availableRoutes: StateFlow<List<AudioRoute>> = _availableRoutes

        private val _activeRoute = MutableStateFlow(AudioRoute.EARPIECE)
        val activeRoute: StateFlow<AudioRoute> = _activeRoute

        private val _isNearEar = MutableStateFlow(false)
        val isNearEar: StateFlow<Boolean> = _isNearEar

        private val audioDeviceCallback =
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    if (!active || addedDevices.isNullOrEmpty()) return
                    val addedRoutes = addedDevices.mapNotNull { deviceTypeToRoute(it.type) }
                    if (addedRoutes.isEmpty()) return
                    refreshDevices()
                    val preferred =
                        when {
                            AudioRoute.BLUETOOTH in addedRoutes && AudioRoute.BLUETOOTH in _availableRoutes.value -> AudioRoute.BLUETOOTH
                            AudioRoute.WIRED in addedRoutes && AudioRoute.WIRED in _availableRoutes.value -> AudioRoute.WIRED
                            else -> null
                        }
                    if (preferred != null && preferred != _activeRoute.value) {
                        Log.d(TAG, "Auto-switching to newly connected audio route: $preferred")
                        selectRoute(preferred)
                    }
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    if (!active || removedDevices.isNullOrEmpty()) return
                    refreshDevices()
                    if (_activeRoute.value !in _availableRoutes.value) {
                        val fallback =
                            when {
                                AudioRoute.BLUETOOTH in _availableRoutes.value -> AudioRoute.BLUETOOTH
                                AudioRoute.WIRED in _availableRoutes.value -> AudioRoute.WIRED
                                defaultSpeakerOnFallback -> AudioRoute.SPEAKER
                                else -> AudioRoute.EARPIECE
                            }
                        Log.d(TAG, "Active audio route removed; falling back to: $fallback")
                        selectRoute(fallback)
                    }
                }
            }

        private val proximityListener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val distance = event.values.firstOrNull() ?: return
                    val maxRange = event.sensor.maximumRange.coerceAtLeast(1f)
                    val near = distance < maxRange && distance < 5f
                    _isNearEar.value = near
                }

                override fun onAccuracyChanged(
                    sensor: Sensor?,
                    accuracy: Int,
                ) = Unit
            }

        @Volatile internal var telecomRoute: ((AudioRoute) -> Unit)? = null

        internal fun telecomSelected(route: AudioRoute) {
            _activeRoute.value = route
            updateProximityWakeLock(active && route == AudioRoute.EARPIECE)
        }

        internal fun telecomAvailable(routes: List<AudioRoute>) {
            _availableRoutes.value = routes
        }

        fun start(defaultSpeaker: Boolean = false) {
            if (active || audioManager == null) return
            active = true
            defaultSpeakerOnFallback = defaultSpeaker
            if (telecomRoute != null) {
                telecomSelected(_activeRoute.value)
                if (defaultSpeaker && _activeRoute.value == AudioRoute.EARPIECE) selectRoute(AudioRoute.SPEAKER)
                return
            }
            previousMode = audioManager.mode

            val attrs =
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            focusRequest =
                AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                    .also { audioManager.requestAudioFocus(it) }

            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isMicrophoneMute = false
            if (!deviceCallbackRegistered) {
                audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
                deviceCallbackRegistered = true
            }
            refreshDevices()

            val initial =
                when {
                    AudioRoute.BLUETOOTH in _availableRoutes.value -> AudioRoute.BLUETOOTH
                    AudioRoute.WIRED in _availableRoutes.value -> AudioRoute.WIRED
                    defaultSpeaker -> AudioRoute.SPEAKER
                    else -> AudioRoute.EARPIECE
                }
            selectRoute(initial)
        }

        fun refreshDevices() {
            val am = audioManager ?: return
            val routes = mutableSetOf(AudioRoute.SPEAKER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                for (dev in am.availableCommunicationDevices) {
                    when (dev.type) {
                        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> routes += AudioRoute.EARPIECE
                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> routes += AudioRoute.SPEAKER
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> routes += AudioRoute.BLUETOOTH
                        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET ->
                            routes += AudioRoute.WIRED
                    }
                }
            } else {
                routes += AudioRoute.EARPIECE
            }
            _availableRoutes.value =
                listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER, AudioRoute.BLUETOOTH, AudioRoute.WIRED).filter { it in routes }
        }

        fun selectRoute(route: AudioRoute) {
            telecomRoute?.let {
                it(route)
                return
            }
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetTypes =
                    when (route) {
                        AudioRoute.EARPIECE -> setOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
                        AudioRoute.SPEAKER -> setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
                        AudioRoute.BLUETOOTH -> setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
                        AudioRoute.WIRED ->
                            setOf(
                                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                                AudioDeviceInfo.TYPE_USB_HEADSET,
                            )
                    }
                val device = am.availableCommunicationDevices.firstOrNull { it.type in targetTypes }
                if (device != null) {
                    am.setCommunicationDevice(device)
                    _activeRoute.value = route
                }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = (route == AudioRoute.SPEAKER)
                _activeRoute.value = route
            }
            updateProximityWakeLock(enable = active && _activeRoute.value == AudioRoute.EARPIECE)
        }

        fun cycleSpeaker() {
            val next = if (_activeRoute.value == AudioRoute.SPEAKER) AudioRoute.EARPIECE else AudioRoute.SPEAKER
            selectRoute(next)
        }

        fun stop() {
            if (telecomRoute != null) {
                telecomRoute = null
                active = false
                updateProximityWakeLock(false)
                _activeRoute.value = AudioRoute.EARPIECE
                _availableRoutes.value = listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER)
                return
            }
            if (!active || audioManager == null) return
            active = false
            if (deviceCallbackRegistered) {
                audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
                deviceCallbackRegistered = false
            }
            updateProximityWakeLock(enable = false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = previousMode
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
            _activeRoute.value = AudioRoute.EARPIECE
        }

        private fun updateProximityWakeLock(enable: Boolean) {
            val sm = sensorManager
            val proxSensor = sm?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
            if (enable && proxSensor != null && !proximitySensorRegistered) {
                proximitySensorRegistered = sm.registerListener(proximityListener, proxSensor, SensorManager.SENSOR_DELAY_NORMAL)
                Log.d(TAG, "Proximity sensor registered=$proximitySensorRegistered (maxRange=${proxSensor.maximumRange})")
            } else if (!enable && proximitySensorRegistered) {
                sm?.unregisterListener(proximityListener)
                proximitySensorRegistered = false
                _isNearEar.value = false
            }

            val pm = powerManager ?: return
            if (enable) {
                val supported = pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)
                Log.d(TAG, "Proximity wakeLock supported=$supported route=${_activeRoute.value}")
                if (!supported) return
                val lock =
                    proximityWakeLock
                        ?: pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "squads:proximity_call").also {
                            proximityWakeLock = it
                        }
                if (!lock.isHeld) {
                    runCatching { lock.acquire() }
                        .onFailure { Log.w(TAG, "Proximity wakeLock acquire failed: ${it.message}") }
                }
            } else {
                val lock = proximityWakeLock ?: return
                if (lock.isHeld) {
                    runCatching { lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
                        .onFailure { Log.w(TAG, "Proximity wakeLock release failed: ${it.message}") }
                }
            }
        }

        private fun deviceTypeToRoute(type: Int): AudioRoute? =
            when (type) {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRoute.EARPIECE
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRoute.SPEAKER
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioRoute.BLUETOOTH
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET ->
                    AudioRoute.WIRED
                else -> null
            }

        private companion object {
            const val TAG = "AudioRoute"
        }
    }
