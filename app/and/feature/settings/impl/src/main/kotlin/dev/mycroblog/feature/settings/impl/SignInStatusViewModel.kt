package dev.mycroblog.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.SignInRepository
import dev.mycroblog.core.data.SignInStatus
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Whether a sign-in is under way, so that the server screen does not start a second one, and whether a server may be
 * read without an account: only while there is no account, since the screens then show an account.
 */
@HiltViewModel
class SignInStatusViewModel @Inject constructor(signIn: SignInRepository, accounts: AccountRepository) : ViewModel() {
    val signingIn: StateFlow<Boolean> = signIn.status
        .map { it is SignInStatus.InProgress }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), false)

    val canRead: StateFlow<Boolean> = accounts.accounts
        .map { it.isEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), true)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
