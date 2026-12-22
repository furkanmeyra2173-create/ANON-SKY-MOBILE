package com.anon.sky

import android.app.Application
import com.google.firebase.FirebaseApp

class SkyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Firebase's content provider initializes the default app when a valid
        // google-services.json is present. App Check is installed per build type.
        if (FirebaseApp.getApps(this).isNotEmpty()) {
            AppCheckInstaller.install(this)
        }
    }
}
