package com.meetup.ragclient.data

import com.meetup.ragclient.domain.model.AuthState
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.UserProfile
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.SignOutScope
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Authentication and account lifecycle repository. */
interface AuthRepository {
    val authState: StateFlow<AuthState>
    val isConfigured: Boolean
    val googleWebClientId: String

    suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String? = null): Result<UserProfile>
    suspend fun currentAccessToken(): String?
    suspend fun currentUserId(): String?
    suspend fun signOut(): Result<Unit>
    suspend fun deleteAccount(): Result<Unit>
}

/** Extracts [UserProfile] from Supabase user fields and Google `user_metadata` (C7). */
internal fun extractUserProfile(
    id: String,
    email: String?,
    userMetadata: JsonObject?,
): UserProfile {
    fun metaString(key: String): String? =
        (userMetadata?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    return UserProfile(
        id = id,
        displayName = metaString("full_name") ?: metaString("name"),
        email = email?.trim()?.takeIf { it.isNotEmpty() } ?: metaString("email"),
        avatarUrl = metaString("avatar_url") ?: metaString("picture"),
    )
}

private fun UserInfo.toUserProfile(): UserProfile =
    extractUserProfile(id = id, email = email, userMetadata = userMetadata)

class SupabaseAuthRepository(
    private val supabase: SupabaseClient,
    private val okHttpClient: OkHttpClient,
    private val supabaseUrl: String,
    private val supabaseAnonKey: String,
    override val googleWebClientId: String,
    private val json: Json = Json { ignoreUnknownKeys = true },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AuthRepository {

    override val isConfigured: Boolean =
        supabaseUrl.isNotBlank() && supabaseAnonKey.isNotBlank()

    private val _authState = MutableStateFlow<AuthState>(
        if (isConfigured) AuthState.Loading else AuthState.Unauthenticated,
    )
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    init {
        if (isConfigured) {
            scope.launch {
                supabase.auth.sessionStatus.collect { status ->
                    _authState.value = when (status) {
                        is SessionStatus.Initializing -> AuthState.Loading
                        is SessionStatus.Authenticated -> {
                            val user = status.session.user
                                ?: runCatching { supabase.auth.currentUserOrNull() }.getOrNull()
                                ?: runCatching { supabase.auth.retrieveUserForCurrentSession(updateSession = true) }.getOrNull()
                            if (user != null) {
                                AuthState.Authenticated(user.toUserProfile())
                            } else {
                                AuthState.Unauthenticated
                            }
                        }
                        is SessionStatus.NotAuthenticated,
                        is SessionStatus.RefreshFailure -> AuthState.Unauthenticated
                    }
                }
            }
        }
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
    ): Result<UserProfile> = runCatching {
        if (!isConfigured) {
            throw ChatErrorException(ChatError.ServerError(500, "missing_config", "Supabase URL/key not configured"))
        }
        supabase.auth.signInWith(IDToken) {
            this.idToken = idToken
            provider = Google
            if (!rawNonce.isNullOrBlank()) {
                nonce = rawNonce
            }
        }
        val user = supabase.auth.currentUserOrNull()
            ?: supabase.auth.retrieveUserForCurrentSession(updateSession = true)
        val profile = user.toUserProfile()
        _authState.value = AuthState.Authenticated(profile)
        profile
    }.recoverCatching { throw ChatErrorException(it.toChatError(), cause = it) }

    override suspend fun currentAccessToken(): String? =
        if (!isConfigured) null else supabase.auth.currentAccessTokenOrNull()

    override suspend fun currentUserId(): String? =
        if (!isConfigured) null else supabase.auth.currentUserOrNull()?.id

    override suspend fun signOut(): Result<Unit> = runCatching {
        if (isConfigured) {
            runCatching { supabase.auth.signOut(SignOutScope.LOCAL) }
                .onFailure { supabase.auth.clearSession() }
        }
        _authState.value = AuthState.Unauthenticated
    }

    override suspend fun deleteAccount(): Result<Unit> = runCatching {
        val token = currentAccessToken()
            ?: throw ChatErrorException(ChatError.NotAuthenticated)

        withContext(Dispatchers.IO) {
            val endpoint = "${supabaseUrl.trimEnd('/')}/functions/v1/delete-account"
            val request = Request.Builder()
                .url(endpoint)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("apikey", supabaseAnonKey)
                .build()

            try {
                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val body = response.body?.string()
                        throw ChatErrorException(mapHttpEdgeError(response.code, body, json))
                    }
                }
            } catch (e: IOException) {
                throw ChatErrorException(ChatError.NetworkError(e.message), cause = e)
            }
        }

        // Clear local session regardless of whether remote signOut fails after user deletion.
        runCatching { supabase.auth.signOut(SignOutScope.LOCAL) }
            .onFailure { supabase.auth.clearSession() }
        _authState.value = AuthState.Unauthenticated
    }
}
