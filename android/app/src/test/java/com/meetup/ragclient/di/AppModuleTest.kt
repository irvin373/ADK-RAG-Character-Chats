package com.meetup.ragclient.di

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatImageRepository
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.NotesRepository
import com.meetup.ragclient.data.SseChatClient
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.ui.account.AccountViewModel
import com.meetup.ragclient.ui.auth.SignInViewModel
import com.meetup.ragclient.ui.chat.ChatViewModel
import com.meetup.ragclient.ui.chats.ChatsViewModel
import com.meetup.ragclient.ui.navigation.AccountRoute
import com.meetup.ragclient.ui.navigation.ChatRoute
import com.meetup.ragclient.ui.navigation.ChatsRoute
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.okhttp.OkHttp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.koin.android.ext.koin.androidContext
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.test.verify.verify

@OptIn(ExperimentalCoroutinesApi::class)
class DiMainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

private class TestAppContext : ContextWrapper(null) {
    lateinit var testDir: File

    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = testDir
    override fun getCacheDir(): File = testDir
    override fun getPackageName(): String = "com.meetup.ragclient"
}

private fun createTestContext(dir: File): Context {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
    val instance = allocateMethod.invoke(theUnsafe, TestAppContext::class.java) as TestAppContext
    instance.testDir = dir
    return instance
}

class AppModuleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val mainDispatcherRule = DiMainDispatcherRule()

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `appModule passes Koin static graph verification`() {
        appModule.verify(
            extraTypes = listOf(
                Context::class,
                Application::class,
                ChatRouteParams::class,
                String::class,
                kotlinx.datetime.Clock::class,
                kotlinx.datetime.TimeZone::class,
            ),
        )
    }

    @Test
    fun `appModule loads and resolves repositories and ViewModels with ChatRouteParams`() {
        val context = createTestContext(tempFolder.newFolder("app-data"))
        val jvmSupabaseOverride = module {
            // multiplatform-settings default Android storage requires ContentProvider startup on JVM.
            single<SupabaseClient> {
                createSupabaseClient(
                    supabaseUrl = "https://placeholder.supabase.co",
                    supabaseKey = "placeholder-anon-key",
                ) {
                    httpEngine = OkHttp.create()
                    defaultSerializer = KotlinXSerializer(get())
                    install(Auth) {
                        sessionManager = MemorySessionManager()
                        codeVerifierCache = MemoryCodeVerifierCache()
                    }
                    install(Postgrest)
                    install(Storage)
                }
            }
        }
        val koinApp = koinApplication {
            androidContext(context)
            allowOverride(true)
            modules(appModule, jvmSupabaseOverride)
        }

        try {
            val koin = koinApp.koin
            assertNotNull(koin.get<Json>())
            assertNotNull(koin.get<OkHttpClient>())
            assertNotNull(koin.get<SupabaseClient>())
            assertNotNull(koin.get<SseChatClient>())
            assertNotNull(koin.get<AuthRepository>())
            assertNotNull(koin.get<ChatRepository>())
            assertNotNull(koin.get<ChatImageRepository>())
            assertNotNull(koin.get<NotesRepository>())
            assertNotNull(koin.get<ThemePreferencesRepository>())

            assertNotNull(koin.get<SignInViewModel>())
            assertNotNull(koin.get<ChatsViewModel>())
            assertNotNull(koin.get<AccountViewModel>())

            val nullParamsVm = koin.get<ChatViewModel> {
                parametersOf(ChatRouteParams(characterId = "char-edward"))
            }
            assertEquals("char-edward", nullParamsVm.characterId)
            assertNull(nullParamsVm.uiState.value.sessionId)
            assertNull(nullParamsVm.uiState.value.pendingNoteQuote)

            val sessionOnlyVm = koin.get<ChatViewModel> {
                parametersOf(
                    ChatRouteParams(
                        characterId = "char-edward",
                        sessionId = "sess-only",
                        noteQuote = null,
                    ),
                )
            }
            assertEquals("char-edward", sessionOnlyVm.characterId)
            assertEquals("sess-only", sessionOnlyVm.uiState.value.sessionId)
            assertNull(sessionOnlyVm.uiState.value.pendingNoteQuote)

            val quoteOnly = "quoted \"note\" with spaces\nand punctuation!"
            val quoteOnlyVm = koin.get<ChatViewModel> {
                parametersOf(
                    ChatRouteParams(
                        characterId = "char-edward",
                        sessionId = null,
                        noteQuote = quoteOnly,
                    ),
                )
            }
            assertEquals("char-edward", quoteOnlyVm.characterId)
            assertNull(quoteOnlyVm.uiState.value.sessionId)
            assertEquals(quoteOnly, quoteOnlyVm.uiState.value.pendingNoteQuote)

            val noteQuote = "someone forgot \"the east wing\" keys\nmeet at 23:00? & hurry!"
            val fullParamsVm = koin.get<ChatViewModel> {
                parametersOf(
                    ChatRouteParams(
                        characterId = "char-alphonse",
                        sessionId = "sess-42",
                        noteQuote = noteQuote,
                    ),
                )
            }
            assertEquals("char-alphonse", fullParamsVm.characterId)
            assertEquals("sess-42", fullParamsVm.uiState.value.sessionId)
            assertEquals(noteQuote, fullParamsVm.uiState.value.pendingNoteQuote)
        } finally {
            koinApp.close()
        }
    }

    @Test
    fun `navigation routes round-trip through kotlinx serialization with null and punctuation payloads`() {
        val json = Json

        assertEquals(
            ChatsRoute,
            json.decodeFromString<ChatsRoute>(json.encodeToString(ChatsRoute)),
        )
        assertEquals(
            AccountRoute,
            json.decodeFromString<AccountRoute>(json.encodeToString(AccountRoute)),
        )

        val cases = listOf(
            ChatRoute(characterId = "char-edward", sessionId = null, noteQuote = null),
            ChatRoute(characterId = "char-edward", sessionId = "sess-1", noteQuote = null),
            ChatRoute(
                characterId = "char-alphonse",
                sessionId = null,
                noteQuote = "simple space quote",
            ),
            ChatRoute(
                characterId = "char-alphonse",
                sessionId = "sess-99",
                noteQuote = "Line 1 with \"quotes\", 'apostrophes' & spaces\nLine 2: 100% / ? # = — emoji 🔥",
            ),
        )

        for (route in cases) {
            val encoded = json.encodeToString(route)
            val decoded = json.decodeFromString<ChatRoute>(encoded)
            assertEquals(route, decoded)
        }
    }
}
