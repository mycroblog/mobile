package dev.mycroblog.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.PushRepository
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Only a private notification intent can enqueue a tap. The public launcher never accepts account extras. */
@AndroidEntryPoint
class PushEntryActivity : ComponentActivity() {
    @Inject lateinit var push: PushRepository

    @Inject lateinit var accounts: AccountRepository

    @Inject lateinit var pending: PendingPush

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                val registration = intent.getStringExtra(PushNotifications.REGISTRATION) ?: return@launch
                val account = push.account(registration)?.takeUnless { it.needsSignIn } ?: return@launch
                accounts.show(account)
                pending.tap.value = PushTap(account.context, intent.getStringExtra(PushNotifications.NOTIFICATION))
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
}

class PushTap(val context: ReaderContext, val notificationId: String?)

@Singleton
class PendingPush @Inject constructor() {
    val tap = MutableStateFlow<PushTap?>(null)
}
