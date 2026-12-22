package com.akhilesh.localcast.receive

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.akhilesh.localcast.R
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.IncomingCast
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.PlaybackStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Full-screen player on the receiver. Plain views, so the TV remote's arrows work everywhere. */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var message: TextView
    private var current: IncomingCast? = null
    private var firstStart = true

    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else showMessage("Allow storage access to save videos on this device.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_player)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        playerView = findViewById(R.id.player)
        message = findViewById(R.id.message)
        val topBar = findViewById<View>(R.id.top_bar)
        val saveButton = findViewById<Button>(R.id.save)
        val base = topBar.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.systemBars())
            v.updatePadding(base + i.left, base + i.top, base + i.right)
            insets
        }

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        playerView.player = player
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { topBar.visibility = it })
        playerView.requestFocus()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = report()
            override fun onPlayerError(error: PlaybackException) {
                showMessage(explain(error))
                playerView.showController()
            }
        })
        saveButton.setOnClickListener { save() }

        lifecycleScope.launch {
            Receiver.cast.collect { cast ->
                if (cast == null) finish() else if (cast != current) play(cast)
            }
        }
        lifecycleScope.launch { Receiver.commands.collect(::obey) }
        lifecycleScope.launch {
            while (true) {
                report()
                delay(500)
            }
        }
        lifecycleScope.launch {
            combine(Receiver.cast, SaveService.state) { cast, save -> cast to save }.collect { (cast, save) ->
                val mine = save?.url == cast?.url
                saveButton.text = when {
                    save is SaveState.Saving && mine -> "Saving ${save.percent?.let { "$it%" } ?: "…"}"
                    save is SaveState.Saving -> "Saving another video…"
                    save is SaveState.Saved && mine -> "Saved to this device"
                    save is SaveState.Failed && mine -> "Not saved. Try again"
                    else -> "Save to this device"
                }
            }
        }
    }

    private fun play(cast: IncomingCast) {
        current = cast
        message.isVisible = false
        findViewById<TextView>(R.id.title).text = cast.title
        player.setMediaItem(MediaItem.fromUri(cast.url))
        player.prepare()
        playIfVisible()
    }

    /** Never plays sound from behind another app. */
    private fun playIfVisible() {
        player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    private fun obey(command: Command) {
        when (command) {
            Command.Play -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                if (player.playerError != null) player.prepare()
                message.isVisible = false
                playIfVisible()
            }
            Command.Pause -> player.pause()
            is Command.Seek -> player.seekTo(command.positionMs)
            Command.Stop -> finish()
        }
        report()
    }

    private fun report() {
        // A video that arrived while this one is closing has its own status.
        if (isFinishing || current == null || Receiver.cast.value != current) return
        val error = player.playerError
        Receiver.playback = PlaybackStatus(
            state = when {
                error != null -> PlayState.ERROR
                player.playbackState == Player.STATE_ENDED -> PlayState.ENDED
                !player.playWhenReady -> PlayState.PAUSED
                player.playbackState == Player.STATE_READY -> PlayState.PLAYING
                else -> PlayState.LOADING
            },
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: 0,
            error = error?.let(::explain).orEmpty(),
        )
    }

    private fun explain(error: PlaybackException) = when (error.errorCode) {
        in 2000..2999 -> "Lost the connection to the sender. Press play to try again."
        else -> "This device can't play this video's format. You can still save it."
    }

    private fun showMessage(text: String) {
        message.text = text
        message.isVisible = true
    }

    private fun save() {
        val cast = current ?: return
        val saved = SaveService.state.value
        if (saved is SaveState.Saved && saved.url == cast.url) return
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            askStorage.launch(permission)
            return
        }
        SaveService.save(this, cast.url, cast.title, cast.mime)
    }

    @SuppressLint("RestrictedApi") // Lint mistakes this ordinary Activity method for a library one.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The remote's play/pause keys work even when a button has focus.
        if (event.keyCode in MEDIA_KEYS && playerView.dispatchMediaKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        Receiver.visibleScreens.incrementAndGet()
        if (firstStart) player.play()
        firstStart = false
    }

    override fun onStop() {
        Receiver.visibleScreens.decrementAndGet()
        player.pause()
        super.onStop()
    }

    override fun finish() {
        Receiver.playerClosed(current)
        super.finish()
    }

    override fun onDestroy() {
        // Covers the system closing this screen without calling finish().
        if (isFinishing) Receiver.playerClosed(current)
        player.release()
        super.onDestroy()
    }

    private companion object {
        val MEDIA_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
        )
    }
}
