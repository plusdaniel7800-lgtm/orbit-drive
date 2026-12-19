package com.orbit.drive

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * With notification access, Android lets Orbit see every player's media session (CarPlay through ZLINK/TLINK, Spotify…)
 * and the text of player notifications. It only passes them on: MusicSources decides what is shown.
 */
class MediaListener : NotificationListenerService() {
    companion object {
        private var inst: MediaListener? = null
        fun enabled(ctx: Context) = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

        /** The players Android knows about right now, or null without notification access. */
        fun activeSessions(): List<MediaController>? {
            val l = inst ?: return null
            return try {
                l.msm?.getActiveSessions(ComponentName(l, MediaListener::class.java))
            } catch (e: Exception) { null }
        }

        /** Package names of the active players, for the unit check. */
        fun sessionPackages(): List<String> = activeSessions()?.map { it.packageName } ?: emptyList()
    }

    private var msm: MediaSessionManager? = null
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> MusicSources.sessions(list) }

    override fun onCreate() {
        super.onCreate()
        MusicSources.start(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        inst = this
        MusicSources.start(this)
        // Android starts this by itself after a boot, also on units that do not tell Orbit about the boot
        OverlayService.prepare(this)
        Startup.check(this)
        val m = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        msm = m
        val cn = ComponentName(this, MediaListener::class.java)
        try {
            m.addOnActiveSessionsChangedListener(sessions, cn)
            MusicSources.sessions(m.getActiveSessions(cn))
        } catch (e: SecurityException) {
            Errors.add(this, "media sessions: " + e.message)
        }
    }

    /** A player's notification: its session if it has one, otherwise the song name from the text. */
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val n = sbn.notification ?: return
            val ex = n.extras ?: return
            @Suppress("DEPRECATION") val token: MediaSession.Token? = try {
                ex.getParcelable(Notification.EXTRA_MEDIA_SESSION)
            } catch (e: Exception) { null }
            if (token != null) {
                MusicSources.sessionToken(token, sbn.packageName)
                return
            }
            if ((getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive)
                Errors.seen(this, "notifSeen", sbn.packageName + ": " + (ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""))
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
            val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
            MusicSources.notificationText(title, text, sbn.packageName)
        } catch (e: Exception) {
            Errors.add(this, "notification: " + e.message)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        MusicSources.notificationGone(sbn.packageName)
    }

    override fun onListenerDisconnected() {
        try { msm?.removeOnActiveSessionsChangedListener(sessions) } catch (e: Exception) {}
        if (inst === this) inst = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (inst === this) inst = null
        super.onDestroy()
    }
}
