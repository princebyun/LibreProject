package com.libreproject.app

import android.app.Application
import com.libreproject.core.lok.LokEngineGateway
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class LibreApplication : Application() {

    @Inject
    lateinit var lokEngineGateway: LokEngineGateway

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::lokEngineGateway.isInitialized) {
            appScope.launch {
                lokEngineGateway.trimNativeMemory(level)
            }
        }
    }
}
