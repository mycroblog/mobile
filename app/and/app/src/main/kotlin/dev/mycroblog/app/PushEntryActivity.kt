package dev.mycroblog.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Only a private notification intent can enqueue a tap. The public launcher never accepts account extras. */
@AndroidEntryPoint
class PushEntryActivity : ComponentActivity() {
    @Inject lateinit var notifications: PushNotifications

    @Inject lateinit var accounts: AccountRepository

    @Inject lateinit var pending: PendingPush

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                open(intent)
                startActivity(
                    Intent(this@PushEntryActivity, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ),
                )
            } finally {
                finish()
            }
        }
    }

    /** An account that has to sign in again is only shown, since its screen asks for that. */
    private suspend fun open(tapped: Intent) {
        tapped.getStringExtra(PushNotifications.REGISTRATION)?.let {
            notifications.opened(it, tapped.getStringExtra(PushNotifications.TAG))
        }
        val key = tapped.getStringExtra(PushNotifications.ACCOUNT)
        val account = accounts.accounts.first().find { it.context.key == key } ?: return
        accounts.show(account)
        if (!account.needsSignIn) {
            pending.tap.value = PushTap(account.context, tapped.getStringExtra(PushNotifications.NOTIFICATION))
        }
    }
}

class PushTap(val context: ReaderContext, val notificationId: String?)

@Singleton
class PendingPush @Inject constructor() {
    val tap = MutableStateFlow<PushTap?>(null)
}
