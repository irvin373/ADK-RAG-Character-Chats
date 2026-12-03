package com.meetup.ragclient

import android.app.Application
import com.meetup.ragclient.di.appModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

/** Application entrypoint initializing Koin DI. */
class RagClientApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@RagClientApp)
            modules(appModule)
        }
    }
}
