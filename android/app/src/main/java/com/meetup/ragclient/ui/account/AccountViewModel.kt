package com.meetup.ragclient.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.data.toDisplayMessage
import com.meetup.ragclient.domain.model.AuthState
import com.meetup.ragclient.domain.model.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** UI state for [AccountScreen]. */
data class AccountUiState(
    val user: UserProfile? = null,
    val isDarkChatTheme: Boolean = true,
    val isSigningOut: Boolean = false,
    val isDeletingAccount: Boolean = false,
    val deleteConfirmStep: Int = 0,
    val errorMessage: String? = null,
) {
    val isBusy: Boolean
        get() = isSigningOut || isDeletingAccount
}

private data class AccountLocalState(
    val isSigningOut: Boolean = false,
    val isDeletingAccount: Boolean = false,
    val deleteConfirmStep: Int = 0,
    val errorMessage: String? = null,
) {
    val isBusy: Boolean
        get() = isSigningOut || isDeletingAccount
}

/**
 * Coordinates user profile display (C7), dark/light chat theme preference,
 * sign-out, and two-step account deletion confirmation (AC12).
 */
class AccountViewModel(
    private val authRepository: AuthRepository,
    private val themePreferencesRepository: ThemePreferencesRepository,
) : ViewModel() {

    private val localState = MutableStateFlow(AccountLocalState())

    val uiState: StateFlow<AccountUiState> = combine(
        authRepository.authState,
        themePreferencesRepository.isDarkChatTheme,
        localState,
    ) { authState, isDarkTheme, local ->
        AccountUiState(
            user = (authState as? AuthState.Authenticated)?.user,
            isDarkChatTheme = isDarkTheme,
            isSigningOut = local.isSigningOut,
            isDeletingAccount = local.isDeletingAccount,
            deleteConfirmStep = local.deleteConfirmStep,
            errorMessage = local.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AccountUiState(),
    )

    fun setDarkChatTheme(isDark: Boolean) {
        viewModelScope.launch {
            themePreferencesRepository.setDarkChatTheme(isDark)
        }
    }

    fun signOut(onSignedOut: () -> Unit) {
        if (localState.value.isBusy) return
        viewModelScope.launch {
            localState.update { it.copy(isSigningOut = true, errorMessage = null) }
            authRepository.signOut()
                .onSuccess {
                    localState.update { it.copy(isSigningOut = false, errorMessage = null) }
                    onSignedOut()
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            isSigningOut = false,
                            errorMessage = error.toReadableMessage("Could not sign out."),
                        )
                    }
                }
        }
    }

    fun requestDeleteAccount() {
        if (localState.value.isBusy) return
        localState.update { it.copy(deleteConfirmStep = 1, errorMessage = null) }
    }

    fun advanceDeleteConfirmStep() {
        if (localState.value.isBusy) return
        localState.update { it.copy(deleteConfirmStep = 2) }
    }

    fun dismissDeleteAccount() {
        if (localState.value.isDeletingAccount) return
        localState.update { it.copy(deleteConfirmStep = 0) }
    }

    fun confirmDeleteAccount(onSignedOut: () -> Unit) {
        if (localState.value.isBusy) return
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isDeletingAccount = true,
                    errorMessage = null,
                )
            }
            authRepository.deleteAccount()
                .onSuccess {
                    localState.update {
                        it.copy(
                            isDeletingAccount = false,
                            deleteConfirmStep = 0,
                            errorMessage = null,
                        )
                    }
                    onSignedOut()
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            isDeletingAccount = false,
                            deleteConfirmStep = 0,
                            errorMessage = error.toReadableMessage("Could not delete account."),
                        )
                    }
                }
        }
    }

    fun clearError() {
        localState.update { it.copy(errorMessage = null) }
    }

    private fun Throwable.toReadableMessage(fallback: String): String =
        (this as? ChatErrorException)?.chatError?.toDisplayMessage()
            ?: message?.takeIf { it.isNotBlank() }
            ?: fallback
}
