package com.pravera.flutter_foreground_task.service

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.*
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pravera.flutter_foreground_task.FlutterForegroundTaskLifecycleListener
import com.pravera.flutter_foreground_task.R
import com.pravera.flutter_foreground_task.RequestCode
import com.pravera.flutter_foreground_task.models.*
import com.pravera.flutter_foreground_task.utils.*
import com.pravera.flutter_foreground_task.PreferencesKey as PrefsKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.intArrayOf
import java.io.File
import java.util.concurrent.Executors

/**
 * A service class for implementing foreground service.
 *
 * @author Dev-hwang
 * @version 1.0
 */
class ForegroundService : Service() {
    companion object {
        private val TAG = ForegroundService::class.java.simpleName

        /// Limites, em pixels, de cada bitmap embarcado na notificação.
        private const val PHOTO_MAX_SIZE = 256
        private const val TRACK_MAX_WIDTH = 1080
        private const val TRACK_MAX_HEIGHT = 128
        private const val TITLE_IMAGE_MAX_WIDTH = 360
        private const val TITLE_IMAGE_MAX_HEIGHT = 80

        /// Folga para a foto, a trilha e a imagem do título no limite, com
        /// espaço para a troca de versão de um arquivo.
        private const val BITMAP_CACHE_BYTES = 3 * 1024 * 1024

        private const val ACTION_NOTIFICATION_PRESSED = "onNotificationPressed"
        private const val ACTION_NOTIFICATION_DISMISSED = "onNotificationDismissed"
        private const val ACTION_NOTIFICATION_BUTTON_PRESSED = "onNotificationButtonPressed"
        private const val ACTION_RECEIVE_DATA = "onReceiveData"
        private const val INTENT_DATA_NAME = "intentData"

        private val _isRunningServiceState = MutableStateFlow(false)
        val isRunningServiceState = _isRunningServiceState.asStateFlow()

        private var task: ForegroundTask? = null
        private var taskLifecycleListeners = ForegroundTaskLifecycleListeners()

        fun addTaskLifecycleListener(listener: FlutterForegroundTaskLifecycleListener) {
            taskLifecycleListeners.addListener(listener)
        }

        fun removeTaskLifecycleListener(listener: FlutterForegroundTaskLifecycleListener) {
            taskLifecycleListeners.removeListener(listener)
        }

        fun handleNotificationContentIntent(intent: Intent?) {
            if (intent == null) return

            try {
                // Check if the given intent is a LaunchIntent.
                val isLaunchIntent = (intent.action == Intent.ACTION_MAIN) &&
                        (intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true)
                if (!isLaunchIntent) return

                val data = intent.getStringExtra(INTENT_DATA_NAME)
                if (data == ACTION_NOTIFICATION_PRESSED) {
                    task?.invokeMethod(data, null)
                }
            } catch (e: Exception) {
                Log.e(TAG, e.message, e)
            }
        }

        fun sendData(data: Any?) {
            if (isRunningServiceState.value) {
                task?.invokeMethod(ACTION_RECEIVE_DATA, data)
            }
        }
    }

    private lateinit var foregroundServiceStatus: ForegroundServiceStatus
    private lateinit var foregroundServiceTypes: ForegroundServiceTypes
    private lateinit var foregroundTaskOptions: ForegroundTaskOptions
    private lateinit var foregroundTaskData: ForegroundTaskData
    private lateinit var notificationOptions: NotificationOptions
    private lateinit var notificationContent: NotificationContent
    private var prevForegroundTaskOptions: ForegroundTaskOptions? = null
    private var prevForegroundTaskData: ForegroundTaskData? = null
    private var prevNotificationOptions: NotificationOptions? = null
    private var prevNotificationContent: NotificationContent? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var isTimeout: Boolean = false

    // Executor para tocar sons em thread separada
    private val soundExecutor = Executors.newSingleThreadExecutor()

    // Bitmaps já decodificados, por arquivo e limite.
    private val bitmapCache = object : LruCache<String, CachedBitmap>(BITMAP_CACHE_BYTES) {
        override fun sizeOf(key: String, value: CachedBitmap): Int {
            return value.bitmap.byteCount
        }
    }

    private val customLayoutGuard by lazy { CustomLayoutGuard(this) }

    // Se a última notificação montada usa o layout customizado. Cada post entrega a notificação
    // montada logo antes dele, com o mesmo conteúdo.
    private var isCustomLayoutNotification = false

    // A broadcast receiver that handles intents that occur in the foreground service.
    private var broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return

            try {
                // This intent has not sent from the current package.
                val iPackageName = intent.`package`
                val cPackageName = packageName
                if (iPackageName != cPackageName) {
                    Log.d(TAG, "This intent has not sent from the current package. ($iPackageName != $cPackageName)")
                    return
                }

                val action = intent.action ?: return
                val data = intent.getStringExtra(INTENT_DATA_NAME)
                task?.invokeMethod(action, data)
            } catch (e: Exception) {
                Log.e(TAG, e.message, e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerBroadcastReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isTimeout = false
        loadDataFromPreferences()

        // Com stopWithTask ativo, o serviço é derrubado quando todas as activities pausam.
        val prefs = getSharedPreferences(PrefsKey.FOREGROUND_TASK_OPTIONS_PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(PrefsKey.STOP_WITH_TASK) && prefs.getBoolean(PrefsKey.STOP_WITH_TASK, false)) {
            (application as? Application)?.let {
                TrackVisibilityUtils.install(it) {
                    // Passar true para preservar reattach de fabricante.
                    stopForegroundService(true)
                }
            }
        }

        var action = foregroundServiceStatus.action
        val isSetStopWithTaskFlag = ForegroundServiceUtils.isSetStopWithTaskFlag(this)

        if (action == ForegroundServiceAction.API_START) {
            RestartBudget.reset(this)
        }

        if (action == ForegroundServiceAction.API_STOP) {
            stopForegroundService(true)
            return START_NOT_STICKY
        }

        try {
            if (intent == null) {
                ForegroundServiceStatus.setData(this, ForegroundServiceAction.RESTART)
                foregroundServiceStatus = ForegroundServiceStatus.getData(this)
                action = foregroundServiceStatus.action
            }

            when (action) {
                ForegroundServiceAction.API_START,
                ForegroundServiceAction.API_RESTART -> {
                    startForegroundService()
                    createForegroundTask()
                }
                ForegroundServiceAction.API_UPDATE -> {
                    updateNotification()
                    playCustomSound()
                    playVibration()
                    val prevCallbackHandle = prevForegroundTaskData?.callbackHandle
                    val currCallbackHandle = foregroundTaskData.callbackHandle
                    if (prevCallbackHandle != currCallbackHandle) {
                        createForegroundTask()
                    } else {
                        val prevEventAction = prevForegroundTaskOptions?.eventAction
                        val currEventAction = foregroundTaskOptions.eventAction
                        if (prevEventAction != currEventAction) {
                            updateForegroundTask()
                        }
                    }
                }
                ForegroundServiceAction.REBOOT,
                ForegroundServiceAction.RESTART -> {
                    startForegroundService()
                    createForegroundTask()
                    Log.d(TAG, "The service has been restarted by Android OS.")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, e.message, e)

            // startForeground() falhou, e tentar reanexar repete a mesma exceção.
            stopForegroundService(false)
        }

        return if (isSetStopWithTaskFlag) {
            START_NOT_STICKY
        } else {
            START_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        soundExecutor.shutdown()
        bitmapCache.evictAll()
        val isTimeout = this.isTimeout
        destroyForegroundTask(isTimeout)
        stopForegroundService(false)
        unregisterBroadcastReceiver()

        var isCorrectlyStopped = false
        if (::foregroundServiceStatus.isInitialized) {
            isCorrectlyStopped = foregroundServiceStatus.isCorrectlyStopped()
        }

        if (!::foregroundTaskOptions.isInitialized) {
            Log.e(TAG, "foregroundTaskOptions was not properly started.")
            return
        }

        val allowAutoRestart = foregroundTaskOptions.allowAutoRestart
        if (allowAutoRestart && !isCorrectlyStopped && !ForegroundServiceUtils.isSetStopWithTaskFlag(this)) {
            val delayMillis = RestartBudget.consume(this)
            if (delayMillis == null) {
                Log.e(TAG, "The service wasn't properly stopped, but the auto-restart budget is exhausted.")
            } else {
                Log.e(TAG, "The service will be restarted after ${delayMillis}ms because it wasn't properly stopped.")
                RestartReceiver.setRestartAlarm(this, delayMillis)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (ForegroundServiceUtils.isSetStopWithTaskFlag(this)) {
            stopSelf()
        } else {
            // A primeira tentativa é 1s para manter responsivo quando o usuario só limpou a task.
            val delayMillis = RestartBudget.consume(this, firstAttemptDelayMillis = 1000)
            if (delayMillis == null) {
                Log.e(TAG, "Task removed, but the auto-restart budget is exhausted.")
            } else {
                RestartReceiver.setRestartAlarm(this, delayMillis)
            }
        }
    }

    override fun onTimeout(startId: Int) {
        super.onTimeout(startId)
        isTimeout = true
        stopForegroundService(false)
        Log.e(TAG, "The service(id: $startId) timed out and was terminated by the system.")
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        isTimeout = true
        stopForegroundService(false)
        Log.e(TAG, "The service(id: $startId) timed out and was terminated by the system.")
    }

    private fun loadDataFromPreferences() {
        foregroundServiceStatus = ForegroundServiceStatus.getData(applicationContext)
        foregroundServiceTypes = ForegroundServiceTypes.getData(applicationContext)
        if (::foregroundTaskOptions.isInitialized) { prevForegroundTaskOptions = foregroundTaskOptions }
        foregroundTaskOptions = ForegroundTaskOptions.getData(applicationContext)
        if (::foregroundTaskData.isInitialized) { prevForegroundTaskData = foregroundTaskData }
        foregroundTaskData = ForegroundTaskData.getData(applicationContext)
        if (::notificationOptions.isInitialized) { prevNotificationOptions = notificationOptions }
        notificationOptions = NotificationOptions.getData(applicationContext)
        if (::notificationContent.isInitialized) { prevNotificationContent = notificationContent }
        notificationContent = NotificationContent.getData(applicationContext)
    }

    private fun registerBroadcastReceiver() {
        val intentFilter = IntentFilter().apply {
            addAction(ACTION_NOTIFICATION_BUTTON_PRESSED)
            addAction(ACTION_NOTIFICATION_PRESSED)
            addAction(ACTION_NOTIFICATION_DISMISSED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(broadcastReceiver, intentFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(broadcastReceiver, intentFilter)
        }
    }

    private fun unregisterBroadcastReceiver() {
        unregisterReceiver(broadcastReceiver)
    }

    @SuppressLint("WrongConstant", "SuspiciousIndentation")
    private fun startForegroundService() {
        RestartReceiver.cancelRestartAlarm(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        }

        val serviceId = notificationOptions.serviceId
        val notification = createNotification()
        postGuarded {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(serviceId, notification, foregroundServiceTypes.value)
            } else {
                startForeground(serviceId, notification)
            }
        }

        releaseLockMode()
        acquireLockMode()

        _isRunningServiceState.update { true }

        // Serviço está em foreground e é seguro limpar o reinício.
        RestartBudget.reset(this)
    }

    private fun attachForegroundTask() {
        RestartReceiver.cancelRestartAlarm(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel()
        }

        val serviceId = notificationOptions.serviceId
        val notification = createNotification()
        postGuarded {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(serviceId, notification, foregroundServiceTypes.value)
            } else {
                startForeground(serviceId, notification)
            }
        }
    }

    /**
     * Entrega a notificação ao sistema registrando o post na guarda quando ela usa o layout
     * customizado. Se a entrega falhar, a marca gravada para ela é desfeita.
     *
     * @param post chamada que entrega ao sistema a notificação montada logo antes.
     */
    private inline fun postGuarded(post: () -> Unit) {
        val marked = isCustomLayoutNotification && customLayoutGuard.markPending()
        try {
            post()
        } catch (e: Exception) {
            if (marked) {
                customLayoutGuard.cancelPending()
            }
            throw e
        }
    }

    private fun stopForegroundService(shouldReattach: Boolean) {
        if (shouldReattach) {
            try {
                attachForegroundTask()
            } catch (e: Exception) {
                Log.e(TAG, "attachForegroundTask() failed before stop: ${e.message}", e)
            }
        }

        try {
            RestartReceiver.cancelRestartAlarm(this)
            releaseLockMode()
            stopForeground(true)
        } catch (e: Exception) {
            Log.e(TAG, "stopForegroundService() teardown failed: ${e.message}", e)
        } finally {
            stopSelf()
            _isRunningServiceState.update { false }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel() {
        val channelId = notificationOptions.channelId
        val channelName = notificationOptions.channelName
        val channelDesc = notificationOptions.channelDescription
        val channelImportance = notificationOptions.channelImportance

        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(channelId, channelName, channelImportance).apply {
                if (channelDesc != null) {
                    description = channelDesc
                }
                enableVibration(notificationOptions.enableVibration)
                if (!notificationOptions.playSound) {
                    setSound(null, null)
                }
                setShowBadge(notificationOptions.showBadge)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        // notification icon
        val icon = notificationContent.icon
        val iconResId = getIconResId(icon)
        val iconBackgroundColor = icon?.backgroundColorRgb?.let(::getRgbColor)

        // notification intent
        val contentIntent = getContentIntent()
        val deleteIntent = getDeleteIntent()

        // notification actions
        var needsRebuildButtons = false
        val prevButtons = prevNotificationContent?.buttons
        val currButtons = notificationContent.buttons
        if (prevButtons != null) {
            if (prevButtons.size != currButtons.size) {
                needsRebuildButtons = true
            } else {
                for (i in currButtons.indices) {
                    if (prevButtons[i] != currButtons[i]) {
                        needsRebuildButtons = true
                        break
                    }
                }
            }
        } else {
            needsRebuildButtons = true
        }

        val useCustomLayout = notificationContent.useCustomLayout && !customLayoutGuard.isBlocked()
        isCustomLayoutNotification = useCustomLayout

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val builder = Notification.Builder(this, notificationOptions.channelId)
            builder.setOngoing(true)
            builder.setShowWhen(notificationOptions.showWhen)
            builder.setSmallIcon(iconResId)
            builder.setContentIntent(contentIntent)
            builder.setContentTitle(notificationContent.title)
            builder.setContentText(notificationContent.text)
            builder.style = Notification.BigTextStyle()
            builder.setVisibility(notificationOptions.visibility)
            builder.setOnlyAlertOnce(notificationOptions.onlyAlertOnce)
            notificationContent.subText?.let { builder.setSubText(it) }
            // Com o corpo customizado a foto é desenhada por ele. Definir o
            // ícone grande aqui também duplicaria a imagem e faria o sistema
            // reservar a largura dele, espremendo o título.
            if (!useCustomLayout) {
                loadPhoto(notificationContent.largeIconPath)?.let {
                    builder.setLargeIcon(it)
                }
            }
            notificationContent.progress?.let {
                builder.setProgress(it.max, it.current, it.indeterminate)
            }
            if (useCustomLayout) {
                // Só a expandida é customizada. A recolhida tem altura fixa e
                // menor do que o corpo customizado, o que cortava a segunda
                // linha no meio; deixá-la com o template padrão resolve e é o
                // que o protótipo desenha de qualquer forma.
                builder.style = Notification.DecoratedCustomViewStyle()
                builder.setCustomBigContentView(buildCustomView(notificationContent))
            }
            if (iconBackgroundColor != null) {
                builder.setColor(iconBackgroundColor)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                builder.setDeleteIntent(deleteIntent)
            }

            val actions = buildNotificationActions(currButtons, needsRebuildButtons)
            for (action in actions) {
                builder.addAction(action)
            }

            return builder.build()
        } else {
            val builder = NotificationCompat.Builder(this, notificationOptions.channelId)
            builder.setOngoing(true)
            builder.setShowWhen(notificationOptions.showWhen)
            builder.setSmallIcon(iconResId)
            builder.setContentIntent(contentIntent)
            builder.setContentTitle(notificationContent.title)
            builder.setContentText(notificationContent.text)
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(notificationContent.text))
            builder.setVisibility(notificationOptions.visibility)
            builder.setOnlyAlertOnce(notificationOptions.onlyAlertOnce)
            notificationContent.subText?.let { builder.setSubText(it) }
            // Com o corpo customizado a foto é desenhada por ele. Definir o
            // ícone grande aqui também duplicaria a imagem e faria o sistema
            // reservar a largura dele, espremendo o título.
            if (!useCustomLayout) {
                loadPhoto(notificationContent.largeIconPath)?.let {
                    builder.setLargeIcon(it)
                }
            }
            notificationContent.progress?.let {
                builder.setProgress(it.max, it.current, it.indeterminate)
            }
            if (useCustomLayout) {
                builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                builder.setCustomBigContentView(buildCustomView(notificationContent))
            }
            if (iconBackgroundColor != null) {
                builder.color = iconBackgroundColor
            }
            if (!notificationOptions.enableVibration) {
                builder.setVibrate(longArrayOf(0L))
            }
            if (!notificationOptions.playSound) {
                builder.setSound(null)
            }
            builder.priority = notificationOptions.priority

            val actions = buildNotificationCompatActions(currButtons, needsRebuildButtons)
            for (action in actions) {
                builder.addAction(action)
            }

            return builder.build()
        }
    }

    private fun updateNotification() {
        val serviceId = notificationOptions.serviceId
        val notification = createNotification()

        attachForegroundTask()

        val nm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            getSystemService(NotificationManager::class.java)
        } else {
            // crash 23+
            ContextCompat.getSystemService(this, NotificationManager::class.java)
        }
        postGuarded {
            nm?.notify(serviceId, notification)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLockMode() {
        if (foregroundTaskOptions.allowWakeLock && (wakeLock == null || wakeLock?.isHeld == false)) {
            wakeLock =
                (applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager).run {
                    newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ForegroundService:WakeLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
        }

        if (foregroundTaskOptions.allowWifiLock && (wifiLock == null || wifiLock?.isHeld == false)) {
            wifiLock =
                (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).run {
                    createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ForegroundService:WifiLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
        }
    }

    private fun releaseLockMode() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                wakeLock = null
            }
        }

        wifiLock?.let {
            if (it.isHeld) {
                it.release()
                wifiLock = null
            }
        }
    }

    private fun createForegroundTask() {
        destroyForegroundTask()

        task = ForegroundTask(
            context = this,
            serviceStatus = foregroundServiceStatus,
            taskData = foregroundTaskData,
            taskEventAction = foregroundTaskOptions.eventAction,
            taskLifecycleListener = taskLifecycleListeners
        )
    }

    private fun updateForegroundTask() {
        task?.update(taskEventAction = foregroundTaskOptions.eventAction)
    }

    private fun destroyForegroundTask(isTimeout: Boolean = false) {
        task?.destroy(isTimeout)
        task = null
    }

    private fun getIconResId(icon: NotificationIcon?): Int {
        try {
            val packageManager = applicationContext.packageManager
            val packageName = applicationContext.packageName
            val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)

            // application icon
            if (icon == null) {
                return appInfo.icon
            }

            // custom icon
            val metaData = appInfo.metaData
            if (metaData != null) {
                return metaData.getInt(icon.metaDataName)
            }

            return 0
        } catch (e: Exception) {
            Log.e(TAG, "getIconResId($icon)", e)
            return 0
        }
    }

    private fun playCustomSound() {
        Log.i(TAG, "playCustomSound: sound = ${notificationContent.sound}")
        val sound = notificationContent.sound ?: return
        val uri = getSoundUri(sound) ?: return

        // Tocar o som em thread separada
        soundExecutor.execute {
            try {
                val r = RingtoneManager.getRingtone(applicationContext, uri)
                r?.play()
            } catch (e: Exception) {
                Log.e(TAG, "playSound($uri)", e)
            }
        }
    }

    private fun playVibration() {
        val vibratePattern = notificationContent.vibratePattern ?: return

        Log.i(TAG, "playVibration: vibratePattern = $vibratePattern")

        if (vibratePattern == "none") {
            return
        }

        // Handle different vibration patterns based on the enum string
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                when (vibratePattern) {
                    "emphasis" -> {
                        // More emphatic vibration: 3 quick pulses
                        val timings = longArrayOf(0, 300, 100, 300, 100, 300)
                        val amplitudes = intArrayOf(
                            VibrationEffect.DEFAULT_AMPLITUDE,
                            VibrationEffect.DEFAULT_AMPLITUDE,
                            0,
                            VibrationEffect.DEFAULT_AMPLITUDE,
                            0,
                            VibrationEffect.DEFAULT_AMPLITUDE
                        )
                        vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
                    }
                    "common" -> {
                        vibrator.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(500)
            }
        } catch (e: Exception) {
            Log.e(TAG, "playVibration()", e)
        }
    }

    private fun getSoundUri(sound: String?): Uri? {
        Log.i(TAG, "getSoundUri called with sound: $sound")
        try {
            val packageManager = applicationContext.packageManager
            val packageName = applicationContext.packageName
            val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)

            // custom icon
            val metaData = appInfo.metaData
            if (metaData != null) {
                val resId = metaData.getInt(sound)
                val uri = Uri.parse("android.resource://$packageName/$resId")
                return uri
            }

            return null
        } catch (e: Exception) {
            Log.e(TAG, "getSoundUri($sound)", e)
            return null
        }
    }

    private fun getContentIntent(): PendingIntent {
        val packageManager = applicationContext.packageManager
        val packageName = applicationContext.packageName
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            putExtra(INTENT_DATA_NAME, ACTION_NOTIFICATION_PRESSED)

            // set initialRoute
            val initialRoute = notificationContent.initialRoute
            if (initialRoute != null) {
                putExtra("route", initialRoute)
            }
        }

        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }

        return PendingIntent.getActivity(this, RequestCode.NOTIFICATION_PRESSED, intent, flags)
    }

    private fun getDeleteIntent(): PendingIntent {
        val intent = Intent(ACTION_NOTIFICATION_DISMISSED).apply {
            setPackage(packageName)
        }

        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }

        return PendingIntent.getBroadcast(this, RequestCode.NOTIFICATION_DISMISSED, intent, flags)
    }

    private fun getRgbColor(rgb: String): Int? {
        val rgbSet = rgb.split(",")
        return if (rgbSet.size == 3) {
            Color.rgb(rgbSet[0].toInt(), rgbSet[1].toInt(), rgbSet[2].toInt())
        } else {
            null
        }
    }

    private fun getTextSpan(text: String, color: Int?): Spannable {
        return if (color != null) {
            SpannableString(text).apply {
                setSpan(ForegroundColorSpan(color), 0, length, 0)
            }
        } else {
            SpannableString(text)
        }
    }

    /// Monta o corpo customizado da notificação expandida.
    ///
    /// Só o corpo: o cabeçalho continua sendo do sistema, via
    /// DecoratedCustomViewStyle. A trilha chega pronta como imagem porque o
    /// RemoteViews não permite posicionar um ícone sobre uma barra.
    private fun buildCustomView(
        notificationContent: NotificationContent
    ): RemoteViews {
        val views = RemoteViews(packageName, R.layout.fft_notification_expanded)

        views.setTextViewText(R.id.fft_notification_title, notificationContent.title)

        val titleImage = loadBitmap(
            notificationContent.titleImagePath,
            TITLE_IMAGE_MAX_WIDTH,
            TITLE_IMAGE_MAX_HEIGHT
        )
        if (titleImage == null) {
            views.setViewVisibility(R.id.fft_notification_title_image, View.GONE)
        } else {
            views.setImageViewBitmap(R.id.fft_notification_title_image, titleImage)
            views.setContentDescription(
                R.id.fft_notification_title_image,
                notificationContent.titleImageDescription?.takeIf { it.isNotBlank() }
            )
            views.setViewVisibility(R.id.fft_notification_title_image, View.VISIBLE)
        }

        val emphasis = notificationContent.emphasisText
        if (emphasis.isNullOrBlank()) {
            views.setViewVisibility(R.id.fft_notification_emphasis, View.GONE)
            views.setTextViewTextSize(
                R.id.fft_notification_title, TypedValue.COMPLEX_UNIT_SP, 22f
            )
        } else {
            views.setTextViewText(R.id.fft_notification_emphasis, emphasis)
            views.setViewVisibility(R.id.fft_notification_emphasis, View.VISIBLE)
            views.setTextViewTextSize(
                R.id.fft_notification_title, TypedValue.COMPLEX_UNIT_SP, 16f
            )
        }

        if (notificationContent.text.isBlank()) {
            views.setViewVisibility(R.id.fft_notification_text, View.GONE)
        } else {
            views.setTextViewText(R.id.fft_notification_text, notificationContent.text)
            views.setViewVisibility(R.id.fft_notification_text, View.VISIBLE)
        }

        val textIconResId = resolveDrawableResId(notificationContent.textIconName)
        if (textIconResId == 0) {
            views.setViewVisibility(R.id.fft_notification_text_icon, View.GONE)
        } else {
            views.setImageViewResource(R.id.fft_notification_text_icon, textIconResId)
            views.setViewVisibility(R.id.fft_notification_text_icon, View.VISIBLE)
        }

        val photo = loadPhoto(notificationContent.largeIconPath)
        if (photo == null) {
            views.setViewVisibility(R.id.fft_notification_photo, View.GONE)
        } else {
            views.setImageViewBitmap(R.id.fft_notification_photo, photo)
            views.setViewVisibility(R.id.fft_notification_photo, View.VISIBLE)
        }

        val track = loadBitmap(
            notificationContent.trackImagePath, TRACK_MAX_WIDTH, TRACK_MAX_HEIGHT
        )
        if (track == null) {
            views.setViewVisibility(R.id.fft_notification_track, View.GONE)
        } else {
            views.setImageViewBitmap(R.id.fft_notification_track, track)
            views.setViewVisibility(R.id.fft_notification_track, View.VISIBLE)
        }

        return views
    }

    /// Resolve um drawable do app pelo nome. Retorna 0 quando não existe, que é
    /// o valor que o Android usa para "nenhum resource".
    private fun resolveDrawableResId(name: String?): Int {
        if (name.isNullOrBlank()) {
            return 0
        }

        return resources.getIdentifier(name, "drawable", packageName)
    }

    /// Carrega a foto, usada tanto como ícone grande quanto no corpo customizado.
    private fun loadPhoto(path: String?): Bitmap? {
        return loadBitmap(path, PHOTO_MAX_SIZE, PHOTO_MAX_SIZE)
    }

    /// Carrega uma imagem do disco reduzida para caber em maxWidth x maxHeight.
    ///
    /// O arquivo é gravado pelo app, não pelo plugin. Uma falha de leitura não
    /// pode derrubar a notificação: sem imagem, a notificação é exibida sem o
    /// ícone grande.
    private fun loadBitmap(path: String?, maxWidth: Int, maxHeight: Int): Bitmap? {
        if (path.isNullOrBlank()) {
            return null
        }

        return try {
            val file = File(path)
            if (!file.exists()) {
                null
            } else {
                val key = "$path|$maxWidth|$maxHeight"
                val lastModified = file.lastModified()
                val length = file.length()
                val cached = bitmapCache.get(key)
                if (cached != null &&
                    cached.lastModified == lastModified &&
                    cached.length == length
                ) {
                    return cached.bitmap
                }

                val options = sampledOptions(path, maxWidth, maxHeight)
                val bitmap = BitmapFactory.decodeFile(path, options)
                    ?.let { scaleToFit(it, maxWidth, maxHeight) }
                if (bitmap == null) {
                    bitmapCache.remove(key)
                } else {
                    bitmapCache.put(key, CachedBitmap(lastModified, length, bitmap))
                }
                bitmap
            }
        } catch (e: Exception) {
            Log.e(TAG, "loadBitmap", e)
            null
        }
    }

    /// Calcula a maior subamostragem que ainda deixa o bitmap maior ou igual ao
    /// tamanho final, para o decode ficar barato sem perder nitidez. O ajuste
    /// fino até o limite fica com scaleToFit, já que inSampleSize só anda em
    /// potências de 2.
    private fun sampledOptions(
        path: String,
        maxWidth: Int,
        maxHeight: Int
    ): BitmapFactory.Options {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)

        var sampleSize = 1
        while (
            bounds.outWidth / (sampleSize * 2) >= maxWidth ||
            bounds.outHeight / (sampleSize * 2) >= maxHeight
        ) {
            sampleSize *= 2
        }

        return BitmapFactory.Options().apply { inSampleSize = sampleSize }
    }

    /// Reduz o bitmap, mantendo a proporção, até caber em maxWidth x maxHeight.
    private fun scaleToFit(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val scale = minOf(
            maxWidth.toFloat() / bitmap.width,
            maxHeight.toFloat() / bitmap.height
        )
        if (scale >= 1f) {
            return bitmap
        }

        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private fun buildNotificationActions(
        buttons: List<NotificationButton>,
        needsRebuild: Boolean = false
    ): List<Notification.Action> {
        val actions = mutableListOf<Notification.Action>()
        for (i in buttons.indices) {
            val intent = Intent(ACTION_NOTIFICATION_BUTTON_PRESSED).apply {
                setPackage(packageName)
                putExtra(INTENT_DATA_NAME, buttons[i].id)
            }
            var flags = PendingIntent.FLAG_IMMUTABLE
            if (needsRebuild) {
                flags = flags or PendingIntent.FLAG_CANCEL_CURRENT
            }
            val textColor = buttons[i].textColorRgb?.let(::getRgbColor)
            val text = getTextSpan(buttons[i].text, textColor)
            val pendingIntent =
                PendingIntent.getBroadcast(this, i + 1, intent, flags)
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Notification.Action.Builder(null, text, pendingIntent).build()
            } else {
                Notification.Action.Builder(0, text, pendingIntent).build()
            }
            actions.add(action)
        }

        return actions
    }

    private fun buildNotificationCompatActions(
        buttons: List<NotificationButton>,
        needsRebuild: Boolean = false
    ): List<NotificationCompat.Action> {
        val actions = mutableListOf<NotificationCompat.Action>()
        for (i in buttons.indices) {
            val intent = Intent(ACTION_NOTIFICATION_BUTTON_PRESSED).apply {
                setPackage(packageName)
                putExtra(INTENT_DATA_NAME, buttons[i].id)
            }
            var flags = PendingIntent.FLAG_IMMUTABLE
            if (needsRebuild) {
                flags = flags or PendingIntent.FLAG_CANCEL_CURRENT
            }
            val textColor = buttons[i].textColorRgb?.let(::getRgbColor)
            val text = getTextSpan(buttons[i].text, textColor)
            val pendingIntent =
                PendingIntent.getBroadcast(this, i + 1, intent, flags)
            val action = NotificationCompat.Action.Builder(0, text, pendingIntent).build()
            actions.add(action)
        }

        return actions
    }
}

/// Bitmap em cache junto com a versão do arquivo de onde veio.
private class CachedBitmap(
    val lastModified: Long,
    val length: Long,
    val bitmap: Bitmap
)