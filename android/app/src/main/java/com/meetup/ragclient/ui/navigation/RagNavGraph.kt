package com.meetup.ragclient.ui.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.di.ChatRouteParams
import com.meetup.ragclient.domain.model.AuthState
import com.meetup.ragclient.ui.account.AccountScreen
import com.meetup.ragclient.ui.auth.SignInScreen
import com.meetup.ragclient.ui.chat.ChatScreen
import com.meetup.ragclient.ui.chat.ChatViewModel
import com.meetup.ragclient.ui.chats.ChatsScreen
import com.meetup.ragclient.ui.theme.ChatTheme
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

/** Type-safe route for the Chats home feed. */
@Serializable
data object ChatsRoute

/** Type-safe route for a character chat thread supporting optional session and note quote. */
@Serializable
data class ChatRoute(
    val characterId: String,
    val sessionId: String? = null,
    val noteQuote: String? = null,
)

/** Type-safe route for the Account, theme toggle, and deletion screen. */
@Serializable
data object AccountRoute

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}

/**
 * Root Compose host collecting persisted theme preference (dark by default) and
 * [AuthRepository.authState] to route between Loading, Sign-In, and the authenticated [NavHost].
 */
@Composable
fun RagAppRoot(
    modifier: Modifier = Modifier,
    authRepository: AuthRepository = koinInject(),
    themePreferencesRepository: ThemePreferencesRepository = koinInject(),
) {
    val isDark by themePreferencesRepository.isDarkChatTheme
        .collectAsStateWithLifecycle(initialValue = true)
    val authState by authRepository.authState.collectAsStateWithLifecycle()

    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = view.context.findActivityOrNull()?.window
        if (window != null) {
            SideEffect {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }
    }

    ChatTheme(darkTheme = isDark) {
        when (authState) {
            AuthState.Loading -> {
                Surface(
                    modifier = modifier.fillMaxSize(),
                    color = ChatTheme.palette.background,
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }

            AuthState.Unauthenticated -> {
                SignInScreen(
                    onSignedIn = {},
                    modifier = modifier,
                )
            }

            is AuthState.Authenticated -> {
                RagAuthenticatedNavHost(modifier = modifier)
            }
        }
    }
}

@Composable
private fun RagAuthenticatedNavHost(
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    NavHost(
        navController = navController,
        startDestination = ChatsRoute,
        modifier = modifier.fillMaxSize(),
    ) {
        composable<ChatsRoute> {
            ChatsScreen(
                onOpenChat = { characterId, sessionId, noteQuote ->
                    navController.navigate(ChatRoute(characterId, sessionId, noteQuote))
                },
                onOpenAccount = {
                    navController.navigate(AccountRoute)
                },
            )
        }

        composable<ChatRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<ChatRoute>()
            val vm: ChatViewModel = koinViewModel(
                key = "${route.characterId}:${route.sessionId}:${route.noteQuote}",
            ) {
                parametersOf(ChatRouteParams(route.characterId, route.sessionId, route.noteQuote))
            }
            ChatScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
            )
        }

        composable<AccountRoute> {
            AccountScreen(
                onBack = { navController.popBackStack() },
                onSignedOut = {
                    navController.popBackStack(ChatsRoute, inclusive = false)
                },
            )
        }
    }
}
