package dev.mycroblog.feature.settings.impl

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.InstanceLookup
import dev.mycroblog.core.model.InstanceSource
import dev.mycroblog.core.model.ServerAddress
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The state of the server screen: it looks up the address the user typed and holds the result.
 *
 * Only the address is kept in [savedStateHandle]: after the process ends, the screen comes back with the typed
 * address alone, with no message and no result, as on iOS, and the user looks it up again.
 */
@HiltViewModel
class ChooseServerViewModel @Inject constructor(
    private val repository: InstanceSource,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val state = MutableStateFlow(ChooseServerUiState(address = savedStateHandle[ADDRESS] ?: ""))
    val uiState: StateFlow<ChooseServerUiState> = state.asStateFlow()

    private var lookup: Job? = null

    /** The address field now holds [text]. A change clears the result, and stops a lookup under way. */
    fun onAddressChange(text: String) {
        if (text == state.value.address) return
        lookup?.cancel()
        state.value = ChooseServerUiState(address = text)
        savedStateHandle[ADDRESS] = text
    }

    /** Looks up the address in the field, or says that it is not an address. */
    fun lookUp() {
        val current = state.value
        if (!current.canLookUp) return
        val address = ServerAddress.parse(current.address)
        if (address == null) {
            state.value = current.copy(lookup = ServerLookupState.InvalidAddress)
            return
        }
        start(address)
    }

    /** Repeats the lookup that failed, of the same address. */
    fun retry() {
        val failed = state.value.lookup as? ServerLookupState.Failed ?: return
        ServerAddress.parse(state.value.address)?.takeIf { it.host == failed.host }?.let(::start)
    }

    private fun start(address: ServerAddress) {
        lookup?.cancel()
        state.update { it.copy(lookup = ServerLookupState.Loading(address.host)) }
        lookup = viewModelScope.launch {
            val lookup = when (val result = repository.lookUp(address)) {
                is InstanceLookup.Found -> ServerLookupState.Found(address.host, result.instance)
                is InstanceLookup.Failed -> ServerLookupState.Failed(address.host, result.failure)
            }
            state.update {
                if (it.lookup is ServerLookupState.Loading && ServerAddress.parse(it.address) == address) {
                    it.copy(lookup = lookup)
                } else {
                    it
                }
            }
        }
    }

    private companion object {
        const val ADDRESS = "address"
    }
}
