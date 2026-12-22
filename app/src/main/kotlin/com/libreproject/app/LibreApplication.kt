package com.libreproject.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.libreproject.core.common.DefaultDispatcher
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.lok.LokRuntimeWarmup
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class LibreApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var lokEngineGateway: LokEngineGateway

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var workingCopyCoordinator: WorkingCopyCoordinator

    @Inject
    @DefaultDispatcher
    lateinit var defaultDispatcher: CoroutineDispatcher

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val appScope by lazy { CoroutineScope(SupervisorJob() + defaultDispatcher) }

    override fun onCreate() {
        super.onCreate()
        if (::workingCopyCoordinator.isInitialized && ::ioDispatcher.isInitialized) {
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            ioScope.launch {
                workingCopyCoordinator.cleanupStaleTempArtifacts()
            }
            // Unpack the engine runtime now rather than on the first document open (single flight,
            // so an ACTION_VIEW open racing this simply waits for the same unpack).
            ioScope.launch {
                runCatching { LokRuntimeWarmup.unpackRuntimeAssets(this@LibreApplication) }
            }
        }
    }

    /** Lets WorkManager build @HiltWorker workers (e.g. WebDAV sync) with their injected dependencies. */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimEngineMemory(level)
    }

    @Deprecated("Deprecated in Android API 34")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        trimEngineMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }

    /** The engine is one per process, so it is trimmed here once and not by every document window. */
    private fun trimEngineMemory(level: Int) {
        if (::lokEngineGateway.isInitialized && ::defaultDispatcher.isInitialized) {
            appScope.launch {
                lokEngineGateway.trimNativeMemory(level)
            }
        }
    }
}
