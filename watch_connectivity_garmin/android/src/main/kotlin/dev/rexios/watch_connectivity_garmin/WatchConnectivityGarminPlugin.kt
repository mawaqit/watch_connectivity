package dev.rexios.watch_connectivity_garmin

import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.ConnectIQ.ConnectIQListener
import com.garmin.android.connectiq.ConnectIQ.IQApplicationInfoListener
import com.garmin.android.connectiq.ConnectIQ.IQConnectType
import com.garmin.android.connectiq.ConnectIQ.IQSdkErrorStatus
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread


/** WatchConnectivityGarminPlugin */
class WatchConnectivityGarminPlugin : FlutterPlugin, MethodCallHandler {
    private val channelName = "watch_connectivity_garmin"
    private val logTag = "WatchConnectivityGarmin"

    val messageHandler = StreamHandler()
    val applicationMessageHandler = StreamHandler()
    val deviceConnectionHandler = StreamHandler()
    val contextHandler = StreamHandler()

    private lateinit var methodChannel: MethodChannel
    private lateinit var messageChannel: EventChannel
    private lateinit var applicationMessageChannel: EventChannel
    private lateinit var deviceConnectionChannel: EventChannel
    private lateinit var contextChannel: EventChannel
    private lateinit var context: Context
    private lateinit var packageManager: PackageManager
    private lateinit var connectIQ: ConnectIQ
    private lateinit var primaryIqApp: IQApp
    private val iqApps = linkedMapOf<String, IQApp>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appStatusQueries = AppStatusQueries(SystemClock::elapsedRealtimeNanos)

    // One thread, so that messages reach Garmin Connect in the order sent
    private lateinit var sendExecutor: ExecutorService

    private companion object {
        const val INITIALIZE_TIMEOUT_MILLIS = 15_000L
        const val APP_STATUS_TIMEOUT_MILLIS = 10_000L
        const val SEND_TIMEOUT_MILLIS = 75_000L

        // The SDK is shared by every engine in the process. Only the plugin
        // that initialized it last may shut it down. Cleared on detach, so it
        // never keeps an engine alive. Used on the main thread only.
        var lastInitialized: WatchConnectivityGarminPlugin? = null
    }

    override fun onAttachedToEngine(flutterPluginBinding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel = MethodChannel(flutterPluginBinding.binaryMessenger, "$channelName/methods")
        messageChannel = EventChannel(flutterPluginBinding.binaryMessenger, "$channelName/messages")
        applicationMessageChannel = EventChannel(
            flutterPluginBinding.binaryMessenger,
            "$channelName/application_messages"
        )
        deviceConnectionChannel = EventChannel(
            flutterPluginBinding.binaryMessenger,
            "$channelName/device_connections"
        )
        contextChannel = EventChannel(flutterPluginBinding.binaryMessenger, "$channelName/context")

        methodChannel.setMethodCallHandler(this)
        messageChannel.setStreamHandler(messageHandler)
        applicationMessageChannel.setStreamHandler(applicationMessageHandler)
        deviceConnectionChannel.setStreamHandler(deviceConnectionHandler)
        contextChannel.setStreamHandler(contextHandler)

        context = flutterPluginBinding.applicationContext

        packageManager = context.packageManager
        sendExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel.setMethodCallHandler(null)
        messageChannel.setStreamHandler(null)
        applicationMessageChannel.setStreamHandler(null)
        deviceConnectionChannel.setStreamHandler(null)
        contextChannel.setStreamHandler(null)
        if (lastInitialized === this) {
            lastInitialized = null
            shutdownSdk()
        }
        appStatusQueries.releaseQueries()
        sendExecutor.shutdown()
    }

    private fun shutdownSdk() {
        try {
            connectIQ.shutdown(context)
        } catch (e: Exception) {
            // Also thrown when there is nothing to shut down
            Log.d(logTag, "Garmin SDK was not shut down: $e")
        }
    }

    override fun onMethodCall(call: MethodCall, result: Result) {
        when (call.method) {
            // Getters
            "isSupported" -> isSupported(result)
            "isPaired" -> isPaired(result)
            "isReachable" -> isReachable(result)
            "getDevices" -> getDevices(result)
            "getAppStatus" -> getAppStatus(call, result)

            // Methods
            "initialize" -> initialize(call, result)
            "sendMessage" -> sendMessage(call, result)
            "sendMessageToApplication" -> sendMessageToApplication(call, result)
            "openGarminConnect" -> openGarminConnect(result)

            // Not implemented
            else -> result.notImplemented()
        }
    }

    private fun initialize(call: MethodCall, result: Result) {
        val applicationId = call.argument<String>("applicationId")!!
        val additionalApplicationIds =
            call.argument<List<String>>("additionalApplicationIds") ?: listOf()
        val applicationIds = listOf(applicationId).plus(additionalApplicationIds).distinct()
        iqApps.clear()
        for (id in applicationIds) {
            iqApps[id] = IQApp(id)
        }
        primaryIqApp = iqApps.getValue(applicationId)

        val connectTypeString = call.argument<String>("connectType")!!
        val connectType = IQConnectType.valueOf(connectTypeString)
        connectIQ = ConnectIQ.getInstance(context, connectType)
        lastInitialized = this
        // Otherwise the previous receiver stays registered, and Android doesn't
        // report a service that is already bound, so onSdkReady never comes.
        shutdownSdk()
        // The SDK calls onSdkReady each time it (re)binds to Garmin Connect's
        // service, e.g. after Garmin Connect restarts. A method call can only be
        // answered once, so reply on the first callback and ignore the rest.
        val replied = AtomicBoolean(false)
        // The SDK doesn't report a service that can't be bound. A later
        // onSdkReady still registers the listeners.
        mainHandler.postDelayed({
            if (replied.compareAndSet(false, true)) {
                result.error("Service unavailable", "Garmin Connect did not answer", null)
            }
        }, INITIALIZE_TIMEOUT_MILLIS)
        // Flutter answers a call that throws, and the timeout would then answer
        // it a second time.
        try {
            connectIQ.initialize(
                context,
                call.argument<Boolean>("autoUI")!!,
                object : ConnectIQListener {
                    override fun onSdkReady() {
                        // Register again on every reconnect: Garmin Connect's
                        // restarted service no longer knows our app registrations.
                        try {
                            listenForMessages()
                        } catch (e: Exception) {
                            // The service can die again right after binding. The
                            // SDK's exceptions are checked, so nothing above us
                            // catches them and they would crash the app.
                            if (replied.compareAndSet(false, true)) {
                                result.error("Service unavailable", e.toString(), null)
                            } else {
                                Log.w(logTag, "Unable to listen for Garmin messages after reconnect", e)
                            }
                            return
                        }
                        if (replied.compareAndSet(false, true)) {
                            result.success(null)
                        }
                    }

                    override fun onInitializeError(status: IQSdkErrorStatus?) {
                        if (replied.compareAndSet(false, true)) {
                            result.error(status.toString(), "Unable to initialize Garmin SDK", null)
                        }
                    }

                    override fun onSdkShutDown() {
                        appStatusQueries.releaseQueries()
                    }
                },
            )

            if (connectType == IQConnectType.TETHERED) {
                val adbPort = call.argument<Int>("adbPort")!!
                connectIQ.adbPort = adbPort
            }
        } catch (e: Exception) {
            if (replied.compareAndSet(false, true)) {
                result.error("Service unavailable", e.toString(), null)
            } else {
                Log.w(logTag, "Unable to initialize Garmin SDK", e)
            }
        }
    }

    private fun listenForMessages() {
        val devices = connectIQ.knownDevices ?: listOf()

        for (device in devices) {
            connectIQ.registerForDeviceEvents(device) { _, status ->
                processDeviceStatus(device, status)
            }
        }

        for (device in connectIQ.connectedDevices ?: listOf()) {
            processDeviceStatus(device, IQDevice.IQDeviceStatus.CONNECTED)
        }
    }

    private fun processDeviceStatus(device: IQDevice, status: IQDevice.IQDeviceStatus) {
        deviceConnectionHandler.success(status == IQDevice.IQDeviceStatus.CONNECTED)
        if (status == IQDevice.IQDeviceStatus.CONNECTED) {
            registerForAppEvents(device)
        } else {
            // The SDK drops its listeners for this device, so no answer comes
            appStatusQueries.releaseQueries(device.deviceIdentifier)
            for (iqApp in iqApps.values) {
                connectIQ.unregisterForApplicationEvents(device, iqApp)
            }
        }
    }

    // Tells Garmin Connect to forward messages from our watch apps on this
    // device. Garmin Connect only learns this from registerForAppEvents, so a
    // missed "device connected" broadcast (some OEM battery managers filter
    // broadcasts to background apps) leaves watch messages undelivered until
    // the next registration. Safe to call repeatedly: the SDK replaces the
    // listener for the same device and app.
    private fun registerForAppEvents(device: IQDevice) {
        for ((applicationId, iqApp) in iqApps) {
            connectIQ.registerForAppEvents(device, iqApp) { _, _, data, messageStatus ->
                if (messageStatus != ConnectIQ.IQMessageStatus.SUCCESS) {
                    return@registerForAppEvents
                }
                for (datum in data) {
                    if (applicationId == primaryIqApp.applicationId) {
                        messageHandler.success(datum)
                    }
                    applicationMessageHandler.success(
                        mapOf("applicationId" to applicationId, "message" to datum)
                    )
                }
            }
        }
    }

    private fun askAppStatus(device: IQDevice, iqApp: IQApp, answer: (String) -> Unit) {
        connectIQ.getApplicationInfo(
            iqApp.applicationId, device, object : IQApplicationInfoListener {
                override fun onApplicationInfoReceived(app: IQApp?) {
                    answer(if (app != null) "installed" else "unknown")
                }

                override fun onApplicationNotInstalled(p0: String?) {
                    answer("notInstalled")
                }
            })
    }

    private fun isSupported(result: Result) {
        val apps = packageManager.getInstalledApplications(0)
        val wearableAppInstalled =
            apps.any { it.packageName == "com.garmin.android.apps.connectmobile" }
        result.success(wearableAppInstalled)
    }

    private fun isPaired(result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        replyFromBackground(result) { connectIQ.knownDevices?.isNotEmpty() ?: false }
    }

    // Asking Garmin Connect's service blocks, so it must not run on the main
    // thread. The SDK throws when the service is down.
    private fun replyFromBackground(result: Result, read: () -> Any?) {
        thread {
            try {
                val value = read()
                mainHandler.post { result.success(value) }
            } catch (e: Exception) {
                mainHandler.post { result.error("Service unavailable", e.toString(), null) }
            }
        }
    }

    private fun isReachable(result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        thread {
            // An exception thrown on this thread would crash the app, e.g.
            // when Garmin Connect's service is down.
            try {
                val connectedDevices = connectIQ.connectedDevices ?: listOf()
                // The app asks isReachable on every start, resume and sync, so
                // refresh the message registration here. It doesn't emit a
                // device connection event, which would trigger another sync.
                // Registration runs on the main thread, where the SDK's
                // receiver reads its listener maps.
                mainHandler.post {
                    for (device in connectedDevices) {
                        try {
                            registerForAppEvents(device)
                        } catch (e: Exception) {
                            Log.w(logTag, "Unable to refresh Garmin app event registration", e)
                        }
                    }
                }
                for (device in connectedDevices) {
                    val status = appStatusQueries.recent(
                        device.deviceIdentifier,
                        primaryIqApp.applicationId,
                        APP_STATUS_TIMEOUT_MILLIS,
                    ) { answer -> askAppStatus(device, primaryIqApp, answer) }
                    if (status == "installed") {
                        result.success(true)
                        return@thread
                    }
                }
                result.success(false)
            } catch (e: Exception) {
                result.error("Service unavailable", e.toString(), null)
            }
        }
    }


    private fun getDevices(result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        replyFromBackground(result) {
            (connectIQ.knownDevices ?: listOf()).map { device ->
                val connected =
                    connectIQ.getDeviceStatus(device) == IQDevice.IQDeviceStatus.CONNECTED
                mapOf(
                    "id" to device.deviceIdentifier.toString(),
                    "name" to (device.friendlyName ?: ""),
                    "status" to if (connected) "connected" else "notConnected",
                )
            }
        }
    }

    private fun getAppStatus(call: MethodCall, result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        val applicationId = call.argument<String>("applicationId")!!
        val iqApp = iqApps[applicationId] ?: IQApp(applicationId)
        val calledAt = SystemClock.elapsedRealtimeNanos()
        thread {
            // An exception thrown on this thread would crash the app, e.g.
            // when Garmin Connect's service is down.
            val status = try {
                connectedAppStatus(iqApp, calledAt)
            } catch (e: Exception) {
                Log.w(logTag, "Unable to get Garmin app status", e)
                "unknown"
            }
            mainHandler.post { result.success(status) }
        }
    }

    private fun connectedAppStatus(iqApp: IQApp, calledAt: Long): String {
        val devices = connectIQ.connectedDevices ?: listOf()
        var allAnswered = devices.isNotEmpty()
        for (device in devices) {
            val status = appStatusQueries.askedSince(
                calledAt,
                device.deviceIdentifier,
                iqApp.applicationId,
                APP_STATUS_TIMEOUT_MILLIS,
            ) { answer -> askAppStatus(device, iqApp, answer) }
            when (status) {
                "installed" -> return "installed"
                "unknown" -> allAnswered = false
            }
        }
        return if (allAnswered) "notInstalled" else "unknown"
    }

    private fun openGarminConnect(result: Result) {
        val intent = packageManager.getLaunchIntentForPackage(
            "com.garmin.android.apps.connectmobile"
        )
        if (intent == null) {
            result.success(false)
            return
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(logTag, "Unable to open Garmin Connect", e)
            result.success(false)
            return
        }
        result.success(true)
    }

    private fun sendMessage(call: MethodCall, result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        sendMessage(primaryIqApp, call.arguments, result)
    }

    private fun sendMessageToApplication(call: MethodCall, result: Result) {
        if (!ensureInitialized(result)) {
            return
        }
        val applicationId = call.argument<String>("applicationId")!!
        val iqApp = iqApps[applicationId]
        if (iqApp == null) {
            result.error("Unknown application", "Application was not registered", applicationId)
            return
        }

        sendMessage(iqApp, call.argument<Any>("message"), result)
    }

    private fun sendMessage(iqApp: IQApp, message: Any?, result: Result) {
        sendExecutor.execute {
            // An exception thrown on this thread would crash the app, e.g.
            // when Garmin Connect's service is down.
            val devices = try {
                connectIQ.connectedDevices ?: listOf()
            } catch (e: Exception) {
                mainHandler.post { result.error("Service unavailable", e.toString(), null) }
                return@execute
            }
            if (devices.isEmpty()) {
                mainHandler.post {
                    result.error("No connected devices", "No Garmin device is connected", null)
                }
                return@execute
            }

            val answers = SendAnswers(devices.map { it.deviceIdentifier }.toSet())
            var exception: Exception? = null
            for (device in devices) {
                val deviceId = device.deviceIdentifier
                try {
                    connectIQ.sendMessage(device, iqApp, message) { _, _, status ->
                        if (status == ConnectIQ.IQMessageStatus.SUCCESS) {
                            answers.accepted(deviceId)
                        } else {
                            answers.failed(deviceId, status.toString())
                        }
                    }
                } catch (e: Exception) {
                    // Another device may still accept the message
                    exception = e
                    answers.failed(deviceId, e.toString())
                }
            }
            // Waiting must not hold up the next message
            thread { replyToSend(answers, exception, result) }
        }
    }

    private fun replyToSend(answers: SendAnswers, exception: Exception?, result: Result) {
        val outcome = answers.await(SEND_TIMEOUT_MILLIS)
        if (outcome.failures.isNotEmpty()) {
            Log.w(logTag, "Message not accepted by Garmin devices: ${outcome.failures}")
        }
        if (outcome.accepted) {
            result.success(null)
        } else if (exception != null) {
            result.error("Service unavailable", exception.toString(), null)
        } else {
            result.error(
                outcome.failures.values.toList().toString(), "Unable to send message", null
            )
        }
    }

    private fun ensureInitialized(result: Result): Boolean {
        if (::connectIQ.isInitialized && ::primaryIqApp.isInitialized) {
            return true
        }

        result.error("Not Initialized", "Garmin SDK is not initialized", null)
        return false
    }
}

class StreamHandler : EventChannel.StreamHandler {
    val sinks = mutableMapOf<String, EventChannel.EventSink>()

    override fun onListen(
        arguments: Any?, events: EventChannel.EventSink?
    ) {
        sinks[arguments as String] = events!!
    }

    override fun onCancel(arguments: Any?) {
        val id = arguments as? String ?: return
        sinks.remove(id)
    }

    fun success(event: Any?) {
        for (sink in sinks.values) {
            sink.success(event)
        }
    }
}
