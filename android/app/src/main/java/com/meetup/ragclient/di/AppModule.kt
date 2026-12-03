package com.meetup.ragclient.di

import com.meetup.ragclient.BuildConfig
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatImageRepository
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.DataStoreThemePreferencesRepository
import com.meetup.ragclient.data.NotesRepository
import com.meetup.ragclient.data.SseChatClient
import com.meetup.ragclient.data.SupabaseAuthRepository
import com.meetup.ragclient.data.SupabaseChatImageRepository
import com.meetup.ragclient.data.SupabaseChatRepository
import com.meetup.ragclient.data.SupabaseNotesRepository
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.domain.logic.SseParser
import com.meetup.ragclient.ui.account.AccountViewModel
import com.meetup.ragclient.ui.auth.SignInViewModel
import com.meetup.ragclient.ui.chat.ChatViewModel
import com.meetup.ragclient.ui.chats.ChatsViewModel
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

/** Navigation/DI parameter wrapper for [ChatViewModel] to avoid Koin positional null-param bugs. */
data class ChatRouteParams(
    val characterId: String,
    val sessionId: String? = null,
    val noteQuote: String? = null,
)

/** Koin dependency module registering JSON, HTTP, Supabase, repository, and ViewModel bindings. */
val appModule = module {
    single<Json> { SseParser.defaultJson }

    single<OkHttpClient> {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    single<SupabaseClient> {
        val url = BuildConfig.SUPABASE_URL.ifBlank { "https://placeholder.supabase.co" }
        val key = BuildConfig.SUPABASE_ANON_KEY.ifBlank { "placeholder-anon-key" }
        createSupabaseClient(
            supabaseUrl = url,
            supabaseKey = key,
        ) {
            httpEngine = OkHttp.create()
            defaultSerializer = KotlinXSerializer(get())
            install(Auth)
            install(Postgrest)
            install(Storage)
        }
    }

    single {
        SseChatClient(
            baseUrl = BuildConfig.SUPABASE_URL,
            anonKey = BuildConfig.SUPABASE_ANON_KEY,
            okHttpClient = get(),
            json = get(),
        )
    }

    single<AuthRepository> {
        SupabaseAuthRepository(
            supabase = get(),
            okHttpClient = get(),
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY,
            googleWebClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
            json = get(),
        )
    }

    single<ChatRepository> {
        SupabaseChatRepository(
            supabase = get(),
            authRepository = get(),
            sseChatClient = get(),
        )
    }

    single<ChatImageRepository> {
        SupabaseChatImageRepository(
            context = androidContext(),
            supabase = get(),
            authRepository = get(),
            okHttpClient = get(),
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY,
            json = get(),
        )
    }

    single<NotesRepository> {
        SupabaseNotesRepository(
            supabase = get(),
            authRepository = get(),
            okHttpClient = get(),
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY,
            json = get(),
        )
    }

    single<ThemePreferencesRepository> {
        DataStoreThemePreferencesRepository(context = androidContext())
    }

    viewModelOf(::SignInViewModel)
    viewModelOf(::ChatsViewModel)
    viewModelOf(::AccountViewModel)
    viewModel { (p: ChatRouteParams) ->
        ChatViewModel(get(), get(), get(), p.characterId, p.sessionId, p.noteQuote)
    }
}
