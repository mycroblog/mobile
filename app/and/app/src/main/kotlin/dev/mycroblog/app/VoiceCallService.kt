package dev.mycroblog.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.feature.voice.impl.ActiveVoice
import dev.mycroblog.feature.voice.impl.VoiceForeground
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TOKEN = "voice.token"
private const val START = "voice.start"
private const val MUTE = "voice.mute"
private const val END = "voice.end"
private const val CHANNEL = "active_voice"
private const val CALL = 719

@Module
@InstallIn(SingletonComponent::class)
abstract class VoiceServiceModule {
    @Binds abstract fun foreground(host: AndroidVoiceHost): VoiceForeground
}

/** All transitions are on the main thread. Only the user-initiated join can start a service. */
@Singleton
class AndroidVoiceHost @Inject constructor(@param:ApplicationContext private val app: Context) : VoiceForeground {
    private var token: String? = null
    private var service: VoiceCallService? = null
    private var pending: CompletableDeferred<Unit>? = null

    override suspend fun start(token: String) {
        check(this.token == null)
        this.token = token
        val started = CompletableDeferred<Unit>()
        pending = started
        app.startForegroundService(Intent(app, VoiceCallService::class.java).setAction(START).putExtra(TOKEN, token))
        withTimeout(5000) { started.await() }
    }

    internal fun attach(token: String, service: VoiceCallService) {
        check(this.token == token)
        this.service = service
        val waiting = pending
        pending = null
        waiting?.complete(Unit)
    }

    override fun microphone(token: String, on: Boolean) {
        check(this.token == token)
        checkNotNull(service).show(token, on)
    }

    override fun stop(token: String) {
        if (token != this.token) return
        this.token = null
        pending?.cancel()
        pending = null
        val current = service
        service = null
        if (current != null) current.remove() else app.stopService(Intent(app, VoiceCallService::class.java))
    }

    internal fun detached(service: VoiceCallService): Boolean {
        if (this.service !== service) return false
        this.service = null
        return true
    }
}

@AndroidEntryPoint
class VoiceCallService : Service() {
    @Inject lateinit var host: AndroidVoiceHost

    @Inject lateinit var voice: ActiveVoice

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val call = voice.current
        if (call == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.getStringExtra(TOKEN) != call.token) return START_NOT_STICKY
        when (intent.action) {
            START -> try {
                show(call.token, false)
                host.attach(call.token, this)
            } catch (_: RuntimeException) {
                call.hangUp()
                remove()
            }

            MUTE -> call.microphone(false)

            END -> call.hangUp()
        }
        return START_NOT_STICKY
    }

    internal fun show(token: String, mic: Boolean) {
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.call_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, VoiceEntryActivity::class.java).setAction(token),
            immutable,
        )
        fun button(action: String, label: Int): Notification.Action {
            val intent = Intent(this, VoiceCallService::class.java).setAction(action).putExtra(TOKEN, token)
                .setIdentifier(token)
            return Notification.Action.Builder(
                null,
                getString(label),
                PendingIntent.getService(this, 0, intent, immutable),
            ).build()
        }
        val notice = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_voice)
            .setContentTitle(getString(R.string.call_title))
            .setContentText(getString(if (mic) R.string.call_live else R.string.call_listening))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (mic) notice.addAction(button(MUTE, R.string.call_mute))
        notice.addAction(button(END, R.string.call_leave))
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (mic) {
            check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        startForeground(CALL, notice.build(), types)
    }

    internal fun remove() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (host.detached(this)) voice.current?.hangUp()
        super.onDestroy()
    }
}

/** Return to an existing in-process call without passing a room or an account to the exported launcher. */
@AndroidEntryPoint
class VoiceEntryActivity : ComponentActivity() {
    @Inject lateinit var voice: ActiveVoice

    @Inject lateinit var accounts: Accounts

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                val call = voice.current?.takeIf { it.token == intent.action } ?: return@launch
                val account =
                    accounts.accounts.first().find { it.context == call.context && !it.needsSignIn } ?: return@launch
                if (voice.current !== call) return@launch
                accounts.show(account)
                if (voice.current !== call) return@launch
                voice.returnToCall.value = call.token
                startActivity(
                    Intent(this@VoiceEntryActivity, MainActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        ),
                )
            } finally {
                finish()
            }
        }
    }
}
