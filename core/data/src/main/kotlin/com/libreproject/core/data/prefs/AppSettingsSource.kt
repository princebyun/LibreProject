package com.libreproject.core.data.prefs

import com.libreproject.core.model.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Read access to [AppSettings] for screens that do not change them. */
interface AppSettingsSource {
    val settings: Flow<AppSettings>

    companion object {
        val DEFAULTS = object : AppSettingsSource {
            override val settings = flowOf(AppSettings())
        }
    }
}
