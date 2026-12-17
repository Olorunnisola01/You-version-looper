package com.example.bibleloop.service

import android.app.Notification
import android.content.ComponentName
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.bibleloop.data.LoopSettings
import com.example.bibleloop.data.SettingsRepository
import com.example.bibleloop.engine.LoopEngine
import com.example.bibleloop.engine.LoopStateHub
import com.example.bibleloop.engine.YOUVERSION_PACKAGE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Notification access is what Android requires before an app may read other apps'
 * media sessions. This service finds YouVersion's session and hands it to the LoopEngine.
 */
class BibleMediaListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var settings = LoopSettings()
    private lateinit var engine: LoopEngine
    private var sessionManager: MediaSessionManager? = null
    private var lastSessionSummary: String? = null

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers -> handleControllers(controllers) }

    private val componentName: ComponentName
        get() = ComponentName(this, BibleMediaListenerService::class.java)

    override fun onCreate() {
        super.onCreate()
        engine = LoopEngine { settings }
        scope.launch {
            SettingsRepository.get(this@BibleMediaListenerService).settings.collect { settings = it }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        LoopStateHub.listenerConnected.value = true
        LoopStateHub.engine = engine
        LoopStateHub.log("Notification listener connected")
        val manager = getSystemService(MediaSessionManager::class.java)
        sessionManager = manager
        try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, componentName)
            handleControllers(manager.getActiveSessions(componentName))
        } catch (e: SecurityException) {
            LoopStateHub.log("Media session access denied: ${e.message}")
        }
    }

    override fun onListenerDisconnected() {
        LoopStateHub.listenerConnected.value = false
        LoopStateHub.log("Notification listener disconnected")
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (e: Exception) {
            LoopStateHub.log("removeOnActiveSessionsChangedListener failed: ${e.message}")
        }
        engine.detach()
        if (LoopStateHub.engine === engine) LoopStateHub.engine = null
        try {
            NotificationListenerService.requestRebind(componentName)
        } catch (e: Exception) {
            LoopStateHub.log("requestRebind failed: ${e.message}")
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Fallback: some devices only expose the session token through the media notification.
        if (sbn == null || sbn.packageName != YOUVERSION_PACKAGE) return
        if (engine.isAttached) return
        val extras = sbn.notification?.extras ?: return
        val token = sessionToken(extras) ?: return
        LoopStateHub.log("Found YouVersion session token in its notification")
        engine.attach(MediaController(this, token))
    }

    override fun onDestroy() {
        scope.cancel()
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (e: Exception) {
            LoopStateHub.log("removeOnActiveSessionsChangedListener failed: ${e.message}")
        }
        engine.detach(silent = true)
        if (LoopStateHub.engine === engine) LoopStateHub.engine = null
        LoopStateHub.listenerConnected.value = false
        super.onDestroy()
    }

    private fun handleControllers(controllers: List<MediaController>?) {
        val list = controllers.orEmpty()
        val summary = list.joinToString { it.packageName }
        if (summary != lastSessionSummary) {
            lastSessionSummary = summary
            LoopStateHub.log("Active media sessions: ${summary.ifEmpty { "none" }}")
        }
        val youVersion = list.firstOrNull { it.packageName == YOUVERSION_PACKAGE } ?: return
        engine.attach(youVersion)
    }

    @Suppress("DEPRECATION")
    private fun sessionToken(extras: Bundle): MediaSession.Token? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        } else {
            extras.getParcelable(Notification.EXTRA_MEDIA_SESSION)
        }
}
