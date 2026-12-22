package com.akhilesh.localcast

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akhilesh.localcast.send.Sender
import com.akhilesh.localcast.ui.HomeScreen
import com.akhilesh.localcast.ui.LocalCastTheme
import com.akhilesh.localcast.ui.Night
import com.akhilesh.localcast.ui.ReceiveScreen
import com.akhilesh.localcast.ui.SendScreen

enum class Screen { HOME, SEND, RECEIVE }

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf(Screen.HOME)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        LocalNetwork.stayOnWifi(this)

        val saved = savedInstanceState?.getString(KEY_SCREEN)
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        screen = when {
            saved != null -> Screen.valueOf(saved)
            // A TV is nearly always the one being cast to.
            isTv -> Screen.RECEIVE
            Sender.state.value.casting -> Screen.SEND
            else -> Screen.HOME
        }
        if (savedInstanceState == null) takeShared(intent)

        setContent {
            val sending by Sender.state.collectAsStateWithLifecycle()
            LocalCastTheme {
                Box(Modifier.fillMaxSize().background(Night).safeDrawingPadding()) {
                    when (screen) {
                        Screen.HOME -> HomeScreen(onSend = { screen = Screen.SEND }, onReceive = { screen = Screen.RECEIVE })
                        Screen.SEND -> SendScreen(onBack = { screen = Screen.HOME })
                        Screen.RECEIVE -> ReceiveScreen(onBack = { screen = Screen.HOME })
                    }
                }
                BackHandler(screen != Screen.HOME) { screen = Screen.HOME }
                // Closing this screen would take away the app's permission to read what was picked.
                BackHandler(screen == Screen.HOME && (sending.casting || sending.sendingFiles)) { moveTaskToBack(true) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SCREEN, screen.name)
    }

    /** Something shared from the gallery or another app. */
    private fun takeShared(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }.filter { it.scheme == "content" } // A file path could point another app at our own private files.
        if (uris.isEmpty()) return
        screen = Screen.SEND
        val type = contentResolver.getType(uris[0]) ?: intent.type.orEmpty()
        if (uris.size == 1 && type.startsWith("video/")) Sender.pickVideo(this, uris[0]) else Sender.pickFiles(this, uris)
    }

    private companion object {
        const val KEY_SCREEN = "screen"
    }
}
