package dev.mycroblog.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.SignInSource
import dev.mycroblog.core.model.SignInStatus
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Prevents another operation while a sign-in is in progress. */
@HiltViewModel
class SignInStatusViewModel @Inject constructor(signIn: SignInSource) : ViewModel() {
    val signingIn: StateFlow<Boolean> = signIn.status
        .map { it is SignInStatus.InProgress }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), false)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
