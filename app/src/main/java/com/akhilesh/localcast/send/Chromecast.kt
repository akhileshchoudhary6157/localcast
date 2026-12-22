package com.akhilesh.localcast.send

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.akhilesh.localcast.LocalNetwork
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.RefusedException
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.api.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import com.google.android.gms.cast.framework.CastOptions as GoogleCastOptions

private val APP_ID = CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID

/** Named in the manifest. Uses Google's standard player, which every Cast device has. */
class CastOptions : OptionsProvider {
    override fun getCastOptions(context: Context): GoogleCastOptions = GoogleCastOptions.Builder()
        .setReceiverApplicationId(APP_ID)
        // CastService already shows a notification with a stop button.
        .setCastMediaOptions(CastMediaOptions.Builder().setNotificationOptions(null).setMediaSessionEnabled(false).build())
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** TVs and sticks with Chromecast. They need no app, but play only the formats Google's player knows. */
object Chromecast {
    private val selector =
        MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent.categoryForCast(APP_ID)).build()

    /** Cast devices nearby, for as long as someone is looking at the list. */
    fun devices(context: Context): Flow<List<MediaRouter.RouteInfo>> {
        // Fire tablets and some phones have no Google services.
        val available = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        if (available != ConnectionResult.SUCCESS) return flowOf(emptyList())
        return callbackFlow {
            val router = MediaRouter.getInstance(context)
            fun publish() {
                trySend(router.routes.filter { it.isEnabled && !it.isDefault && !it.isBluetooth && it.matchesSelector(selector) }.sortedBy { it.name })
            }
            val callback = object : MediaRouter.Callback() {
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
                override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
                override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
            }
            // Starts Google's side of the search.
            CastContext.getSharedInstance(context.applicationContext, ContextCompat.getMainExecutor(context))
                .addOnSuccessListener {
                    router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
                    publish()
                }
                .addOnFailureListener { trySend(emptyList()) }
            awaitClose { router.removeCallback(callback) }
        }
    }

    suspend fun connect(context: Context, route: MediaRouter.RouteInfo): Target {
        val sessions = CastContext.getSharedInstance()?.sessionManager ?: throw IOException("Cast isn't ready")
        val started = CompletableDeferred<CastSession?>()
        val listener = object : SessionManagerListener<CastSession> {
            override fun onSessionStarted(session: CastSession, id: String) { started.complete(session) }
            override fun onSessionStartFailed(session: CastSession, error: Int) { started.complete(null) }
            override fun onSessionStarting(session: CastSession) = Unit
            override fun onSessionEnding(session: CastSession) = Unit
            override fun onSessionEnded(session: CastSession, error: Int) = Unit
            override fun onSessionResuming(session: CastSession, id: String) = Unit
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) { started.complete(session) }
            override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
            override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
        }
        val current = sessions.currentCastSession
        if (current?.isConnected == true && route.isSelected) return ChromecastTarget(context, current, route.name)
        sessions.addSessionManagerListener(listener, CastSession::class.java)
        try {
            route.select()
            val session = withTimeoutOrNull(25_000) { started.await() } ?: throw IOException("No answer from the TV")
            return ChromecastTarget(context, session, route.name)
        } finally {
            sessions.removeSessionManagerListener(listener, CastSession::class.java)
        }
    }
}

/** Everything here runs on the main thread, as Google's library requires. */
private class ChromecastTarget(
    private val context: Context,
    private val session: CastSession,
    override val name: String,
) : Target {
    override val takesFiles get() = false
    override val reconnectHint get() = "Choose it again to reconnect."

    private val player: RemoteMediaClient
        get() = session.takeIf { it.isConnected }?.remoteMediaClient ?: throw IOException("Disconnected")

    override suspend fun cast(port: Int, path: String, file: PhoneFile) {
        val host = LocalNetwork.addresses().firstOrNull() ?: throw RefusedException("Connect this phone to Wi-Fi first.")
        val details = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, file.title) }
        val media = MediaInfo.Builder("http://$host:$port$path")
            .setContentUrl("http://$host:$port$path")
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(file.mime)
            .setMetadata(details)
            .build()
        val result = player.load(MediaLoadRequestData.Builder().setMediaInfo(media).setAutoplay(true).build()).await()
        if (!result.status.isSuccess) {
            throw RefusedException("$name can't play this video. Chromecast plays mostly MP4 files. Installing LocalCast on the TV plays more formats.")
        }
    }

    override suspend fun sendFile(port: Int, path: String, file: PhoneFile): Unit =
        throw RefusedException("To send files, install LocalCast on $name.")

    override suspend fun cancelFiles() = Unit

    override suspend fun send(command: Command) {
        when (command) {
            Command.Play -> player.play()
            Command.Pause -> player.pause()
            Command.Stop -> player.stop()
            is Command.Seek -> player.seek(MediaSeekOptions.Builder().setPosition(command.positionMs).build())
        }
    }

    override suspend fun status(): PlaybackStatus {
        val player = player
        val state = when (player.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> PlayState.PLAYING
            MediaStatus.PLAYER_STATE_PAUSED -> PlayState.PAUSED
            MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> PlayState.LOADING
            else -> when (player.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> PlayState.ENDED
                MediaStatus.IDLE_REASON_ERROR -> PlayState.ERROR
                else -> PlayState.IDLE
            }
        }
        return PlaybackStatus(
            state,
            positionMs = player.approximateStreamPosition.coerceAtLeast(0),
            durationMs = player.streamDuration.coerceAtLeast(0),
            error = if (state == PlayState.ERROR) "This TV can't play this video's format. Installing LocalCast on the TV plays more formats." else "",
        )
    }

    override fun close() {
        CastContext.getSharedInstance()?.sessionManager?.endCurrentSession(true)
    }

    private suspend fun <R : Result> PendingResult<R>.await(): R {
        val done = CompletableDeferred<R>()
        setResultCallback { done.complete(it) }
        return withTimeoutOrNull(30_000) { done.await() } ?: throw IOException("No answer from the TV")
    }
}
