package com.rkvisuals.dynamicisland

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class IslandNotification(
    val seq: Long,
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val icon: Bitmap?,
    val contentIntent: PendingIntent?
)

data class IslandMedia(
    val packageName: String,
    val title: String,
    val artist: String,
    val albumArt: Bitmap?,
    val isPlaying: Boolean
)

/**
 * Shared live state. The listener writes it, the overlay service reads it.
 * Both run in the same app process, so a simple singleton is enough.
 */
object IslandState {

    private val seqCounter = AtomicLong(0)
    fun nextSeq(): Long = seqCounter.incrementAndGet()

    private val _notification = MutableStateFlow<IslandNotification?>(null)
    val notification: StateFlow<IslandNotification?> = _notification.asStateFlow()

    private val _media = MutableStateFlow<IslandMedia?>(null)
    val media: StateFlow<IslandMedia?> = _media.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    @Volatile
    internal var listener: IslandNotificationListener? = null

    @Volatile
    internal var controller: MediaController? = null

    internal fun publishNotification(value: IslandNotification?) {
        _notification.value = value
    }

    internal fun publishMedia(value: IslandMedia?) {
        _media.value = value
    }

    internal fun setListenerConnected(value: Boolean) {
        _listenerConnected.value = value
    }

    /** Hides the pill content and removes the notification from the system shade. */
    fun dismissNotification(key: String) {
        try {
            listener?.cancelNotification(key)
        } catch (_: Throwable) {
            // Listener may have been disconnected; nothing to do.
        }
        if (_notification.value?.key == key) {
            _notification.value = null
        }
    }

    /** Hides the pill content only (keeps the notification in the shade). */
    fun clearNotification() {
        _notification.value = null
    }

    fun mediaPlayPause() {
        val c = controller ?: return
        try {
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
                c.transportControls.pause()
            } else {
                c.transportControls.play()
            }
        } catch (_: Throwable) {
        }
    }

    fun mediaNext() {
        try {
            controller?.transportControls?.skipToNext()
        } catch (_: Throwable) {
        }
    }

    fun mediaPrevious() {
        try {
            controller?.transportControls?.skipToPrevious()
        } catch (_: Throwable) {
        }
    }
}

class IslandNotificationListener : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private val attached = ArrayList<Pair<MediaController, MediaController.Callback>>()

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list ->
            attachControllers(list.orEmpty())
        }

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        IslandPreferences.init(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        IslandState.listener = this
        IslandState.setListenerConnected(true)
        setupMedia()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        teardownMedia()
        IslandState.setListenerConnected(false)
        IslandState.publishNotification(null)
        try {
            NotificationListenerService.requestRebind(
                ComponentName(this, IslandNotificationListener::class.java)
            )
        } catch (_: Throwable) {
            // User may have revoked access; that is fine.
        }
    }

    override fun onDestroy() {
        teardownMedia()
        if (IslandState.listener === this) {
            IslandState.listener = null
        }
        IslandState.setListenerConnected(false)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ Notifications

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        try {
            val settings = IslandPreferences.settings.value
            if (!settings.masterEnabled || !settings.notificationsEnabled) return
            val item = buildNotification(sbn) ?: return
            IslandState.publishNotification(item)
        } catch (t: Throwable) {
            CrashLogger.record(this, "onNotificationPosted", t)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (IslandState.notification.value?.key == sbn.key) {
            IslandState.publishNotification(null)
        }
    }

    private fun buildNotification(sbn: StatusBarNotification): IslandNotification? {
        val n = sbn.notification ?: return null
        if (sbn.packageName == packageName) return null

        val flags = n.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return null
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return null
        if (n.category == Notification.CATEGORY_TRANSPORT) return null

        val extras = n.extras
        if (extras != null &&
            extras.getString(Notification.EXTRA_TEMPLATE) == "android.app.Notification\$MediaStyle"
        ) {
            return null
        }

        var title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            text = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        }
        if (title.isEmpty() && text.isEmpty()) return null

        val appName = loadAppName(sbn.packageName)
        if (title.isEmpty()) title = appName

        return IslandNotification(
            seq = IslandState.nextSeq(),
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            title = title,
            text = text,
            icon = loadAppIcon(sbn),
            contentIntent = n.contentIntent
        )
    }

    private fun loadAppName(pkg: String): String {
        return try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Throwable) {
            pkg
        }
    }

    private fun loadAppIcon(sbn: StatusBarNotification): Bitmap? {
        try {
            return packageManager.getApplicationIcon(sbn.packageName).toBitmap(96, 96)
        } catch (_: Throwable) {
        }
        return try {
            sbn.notification?.smallIcon?.loadDrawable(this)?.toBitmap(96, 96)
        } catch (_: Throwable) {
            null
        }
    }

    // ------------------------------------------------------------------ Media

    private fun setupMedia() {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            sessionManager = msm
            val cn = ComponentName(this, IslandNotificationListener::class.java)
            try {
                msm.removeOnActiveSessionsChangedListener(sessionsListener)
            } catch (_: Throwable) {
            }
            msm.addOnActiveSessionsChangedListener(sessionsListener, cn)
            attachControllers(msm.getActiveSessions(cn))
        } catch (t: Throwable) {
            CrashLogger.record(this, "Media session setup", t)
        }
    }

    private fun teardownMedia() {
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Throwable) {
        }
        detachControllers()
        IslandState.controller = null
        IslandState.publishMedia(null)
    }

    private fun detachControllers() {
        for ((controller, callback) in attached) {
            try {
                controller.unregisterCallback(callback)
            } catch (_: Throwable) {
            }
        }
        attached.clear()
    }

    private fun attachControllers(list: List<MediaController>) {
        detachControllers()
        for (controller in list) {
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    refreshMedia()
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    refreshMedia()
                }

                override fun onSessionDestroyed() {
                    refreshMedia()
                }
            }
            try {
                controller.registerCallback(callback)
                attached.add(Pair(controller, callback))
            } catch (_: Throwable) {
            }
        }
        refreshMedia()
    }

    private fun refreshMedia() {
        try {
            val controllers = attached.map { it.first }
            val chosen = controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: controllers.firstOrNull { it.metadata != null }

            if (chosen == null) {
                IslandState.controller = null
                IslandState.publishMedia(null)
                return
            }

            val md = chosen.metadata
            var title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            if (title.isBlank()) title = "Now playing"

            val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: ""

            val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

            IslandState.controller = chosen
            IslandState.publishMedia(
                IslandMedia(
                    packageName = chosen.packageName ?: "",
                    title = title,
                    artist = artist,
                    albumArt = scaleDown(art),
                    isPlaying = chosen.playbackState?.state == PlaybackState.STATE_PLAYING
                )
            )
        } catch (_: Throwable) {
            // Media apps can die at any moment (DeadObjectException). Ignore and wait for the next event.
        }
    }

    private fun scaleDown(src: Bitmap?, maxSize: Int = 256): Bitmap? {
        if (src == null || src.isRecycled) return null
        return try {
            val biggest = maxOf(src.width, src.height)
            if (biggest <= maxSize) {
                src
            } else {
                val ratio = maxSize.toFloat() / biggest
                Bitmap.createScaledBitmap(
                    src,
                    (src.width * ratio).toInt().coerceAtLeast(1),
                    (src.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            }
        } catch (_: Throwable) {
            src
        }
    }
}
