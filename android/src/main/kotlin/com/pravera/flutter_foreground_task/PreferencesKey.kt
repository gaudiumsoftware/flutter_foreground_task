package com.pravera.flutter_foreground_task

/**
 * Key values for data stored in SharedPreferences.
 *
 * @author Dev-hwang
 * @version 1.0
 */
object PreferencesKey {
    private const val prefix = "com.pravera.flutter_foreground_task.prefs."

    // permissions
    const val NOTIFICATION_PERMISSION_STATUS_PREFS = prefix + "NOTIFICATION_PERMISSION_STATUS"

    // service status
    const val FOREGROUND_SERVICE_STATUS_PREFS = prefix + "FOREGROUND_SERVICE_STATUS"
    const val FOREGROUND_SERVICE_ACTION = "foregroundServiceAction"

    // service types
    const val FOREGROUND_SERVICE_TYPES_PREFS = prefix + "FOREGROUND_SERVICE_TYPES"
    const val FOREGROUND_SERVICE_TYPES = "serviceTypes"

    // notification options
    const val NOTIFICATION_OPTIONS_PREFS = prefix + "NOTIFICATION_OPTIONS"
    const val SERVICE_ID = "serviceId"
    const val NOTIFICATION_ID = "notificationId"
    const val NOTIFICATION_CHANNEL_ID = "notificationChannelId"
    const val NOTIFICATION_CHANNEL_NAME = "notificationChannelName"
    const val NOTIFICATION_CHANNEL_DESC = "notificationChannelDescription"
    const val NOTIFICATION_CHANNEL_IMPORTANCE = "notificationChannelImportance"
    const val NOTIFICATION_PRIORITY = "notificationPriority"
    const val ENABLE_VIBRATION = "enableVibration"
    const val PLAY_SOUND = "playSound"
    const val SHOW_WHEN = "showWhen"
    const val SHOW_BADGE = "showBadge"
    const val ONLY_ALERT_ONCE = "onlyAlertOnce"
    const val VISIBILITY = "visibility"

    // notification content
    const val NOTIFICATION_CONTENT_TITLE = "notificationContentTitle"
    const val NOTIFICATION_CONTENT_TEXT = "notificationContentText"
    const val NOTIFICATION_CONTENT_ICON = "icon"
    const val NOTIFICATION_CONTENT_BUTTONS = "buttons"
    const val NOTIFICATION_LARGE_ICON_PATH = "notificationLargeIconPath"
    const val NOTIFICATION_SUB_TEXT = "notificationSubText"
    const val NOTIFICATION_USE_CUSTOM_LAYOUT = "notificationUseCustomLayout"
    const val NOTIFICATION_TRACK_IMAGE_PATH = "notificationTrackImagePath"
    const val NOTIFICATION_TITLE_IMAGE_PATH = "notificationTitleImagePath"
    const val NOTIFICATION_TITLE_IMAGE_DESCRIPTION = "notificationTitleImageDescription"
    const val NOTIFICATION_TEXT_ICON_NAME = "notificationTextIconName"
    const val NOTIFICATION_EMPHASIS_TEXT = "notificationEmphasisText"
    const val NOTIFICATION_PROGRESS = "notificationProgress"
    const val NOTIFICATION_INITIAL_ROUTE = "initialRoute"
    const val NOTIFICATION_SOUND = "notificationSound"
    const val NOTIFICATION_VIBRATE_PATTERN = "notificationVibratePattern"

    // task options
    const val FOREGROUND_TASK_OPTIONS_PREFS = prefix + "FOREGROUND_TASK_OPTIONS"
    const val TASK_EVENT_ACTION = "taskEventAction" // new
    const val INTERVAL = "interval" // deprecated
    const val IS_ONCE_EVENT = "isOnceEvent" // deprecated
    const val AUTO_RUN_ON_BOOT = "autoRunOnBoot"
    const val AUTO_RUN_ON_MY_PACKAGE_REPLACED = "autoRunOnMyPackageReplaced"
    const val ALLOW_WAKE_LOCK = "allowWakeLock"
    const val ALLOW_WIFI_LOCK = "allowWifiLock"
    const val ALLOW_AUTO_RESTART = "allowAutoRestart"
    const val STOP_WITH_TASK = "stopWithTask"

    // task data
    const val CALLBACK_HANDLE = "callbackHandle"

    // chaves relacionadas ao orçamento de alarm clock para iniciar o serviço novamente
    const val RESTART_BUDGET_PREFS = prefix + "RESTART_BUDGET"
    const val RESTART_ATTEMPT_COUNT = "restartAttemptCount"
    const val RESTART_WINDOW_START = "restartWindowStart"

    // chaves da guarda do layout customizado da notificação
    const val CUSTOM_LAYOUT_GUARD_PREFS = prefix + "CUSTOM_LAYOUT_GUARD"
    const val CUSTOM_LAYOUT_PENDING_PROCESS = "customLayoutPendingProcess"
    const val CUSTOM_LAYOUT_PENDING_PID = "customLayoutPendingPid"
    const val CUSTOM_LAYOUT_PENDING_AT = "customLayoutPendingAt"
    const val CUSTOM_LAYOUT_PENDING_INSTALL = "customLayoutPendingInstall"
    const val CUSTOM_LAYOUT_PENDING_BOOT = "customLayoutPendingBoot"
    const val CUSTOM_LAYOUT_BLOCKED_INSTALL = "customLayoutBlockedInstall"
    const val CUSTOM_LAYOUT_BLOCKED_BOOT = "customLayoutBlockedBoot"
    const val CUSTOM_LAYOUT_CONFIRMED_INSTALL = "customLayoutConfirmedInstall"
    const val CUSTOM_LAYOUT_CONFIRMED_BOOT = "customLayoutConfirmedBoot"
}
