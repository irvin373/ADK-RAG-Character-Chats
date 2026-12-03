package com.meetup.ragclient.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meetup.ragclient.BuildConfig
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.toDisplayMessage
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Nonce pair passed to Google Credential Manager (hashed) and Supabase Auth (raw). */
data class GoogleNoncePair(
    val rawNonce: String,
    val hashedNonce: String,
)

/** UI state for [SignInScreen]. */
data class SignInUiState(
    val isSupabaseConfigured: Boolean,
    val googleWebClientId: String,
    val isSigningIn: Boolean = false,
    val errorMessage: String? = null,
) {
    val isGoogleConfigured: Boolean
        get() = googleWebClientId.isNotBlank()

    val isFullyConfigured: Boolean
        get() = isSupabaseConfigured && isGoogleConfigured
}

/** Coordinates Google ID token sign-in and configuration checks for [SignInScreen]. */
class SignInViewModel(
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val resolvedClientId: String =
        authRepository.googleWebClientId.ifBlank { BuildConfig.GOOGLE_WEB_CLIENT_ID }.trim()

    private val _uiState = MutableStateFlow(
        SignInUiState(
            isSupabaseConfigured = authRepository.isConfigured,
            googleWebClientId = resolvedClientId,
        ),
    )
    val uiState: StateFlow<SignInUiState> = _uiState.asStateFlow()

    /** Generates a fresh raw/SHA-256 nonce pair and marks sign-in in flight. */
    fun prepareGoogleSignIn(): GoogleNoncePair {
        val raw = UUID.randomUUID().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val hashed = digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        _uiState.update { it.copy(isSigningIn = true, errorMessage = null) }
        return GoogleNoncePair(rawNonce = raw, hashedNonce = hashed)
    }

    /** Exchanges the obtained Google ID token with Supabase Auth. */
    fun onGoogleIdTokenReceived(
        idToken: String,
        rawNonce: String,
        onSignedIn: () -> Unit = {},
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSigningIn = true, errorMessage = null) }
            authRepository.signInWithGoogleIdToken(idToken = idToken, rawNonce = rawNonce)
                .onSuccess {
                    _uiState.update { it.copy(isSigningIn = false, errorMessage = null) }
                    onSignedIn()
                }
                .onFailure { error ->
                    val message = (error as? ChatErrorException)?.chatError?.toDisplayMessage()
                        ?: error.message
                        ?: "Sign-in failed. Please try again."
                    _uiState.update { it.copy(isSigningIn = false, errorMessage = message) }
                }
        }
    }

    /** Handles Credential Manager errors or user cancellations (`message == null` on cancel). */
    fun onCredentialFailure(message: String?) {
        _uiState.update { it.copy(isSigningIn = false, errorMessage = message) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
