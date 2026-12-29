package com.libreproject.core.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import androidx.room.Room
import com.libreproject.core.data.AndroidDocumentOriginConnector
import com.libreproject.core.data.AndroidSystemClipboard
import com.libreproject.core.data.CustomFontCatalog
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.HttpUrlConnectionWebDavClient
import com.libreproject.core.data.KeystoreWebDavCredentialStore
import com.libreproject.core.data.OriginWriteQueue
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavHttpClient
import com.libreproject.core.data.DefaultWebDavSaveNotifier
import com.libreproject.core.data.WebDavSaveNotifier
import com.libreproject.core.data.WebDavUploadQueue
import com.libreproject.core.data.WorkManagerOriginWriteQueue
import com.libreproject.core.data.WorkManagerWebDavUploadQueue
import com.libreproject.core.data.db.LibreDatabase
import com.libreproject.core.data.db.LibreDatabaseMigrations
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesSerializer
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.lok.EngineUserName
import com.libreproject.core.lok.SystemClipboard
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DataBindingsModule {

    @Binds
    @Singleton
    abstract fun bindOriginConnector(impl: AndroidDocumentOriginConnector): DocumentOriginConnector

    @Binds
    @Singleton
    abstract fun bindWebDavHttpClient(impl: HttpUrlConnectionWebDavClient): WebDavHttpClient

    @Binds
    @Singleton
    abstract fun bindWebDavCredentialStore(impl: KeystoreWebDavCredentialStore): WebDavCredentialStore

    @Binds
    @Singleton
    abstract fun bindSystemClipboard(impl: AndroidSystemClipboard): SystemClipboard

    @Binds
    abstract fun bindAppSettingsSource(impl: UserPreferencesStore): AppSettingsSource

    @Binds
    abstract fun bindWebDavUploadQueue(impl: WorkManagerWebDavUploadQueue): WebDavUploadQueue

    @Binds
    @Singleton
    abstract fun bindWebDavSaveNotifier(impl: DefaultWebDavSaveNotifier): WebDavSaveNotifier

    @Binds
    abstract fun bindOriginWriteQueue(impl: WorkManagerOriginWriteQueue): OriginWriteQueue

    @Binds
    abstract fun bindCustomFontCatalog(impl: TemplateAndFontVault): CustomFontCatalog

    @Binds
    abstract fun bindTemplateStore(impl: TemplateAndFontVault): TemplateStore
}

@Module
@InstallIn(SingletonComponent::class)
object DataProvidesModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): LibreDatabase {
        return Room.databaseBuilder(
            context,
            LibreDatabase::class.java,
            "libre_project.db",
        )
            .addMigrations(*LibreDatabaseMigrations.ALL)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()
    }

    @Provides
    fun provideEngineUserName(store: UserPreferencesStore): EngineUserName = EngineUserName(store::engineUserName)

    @Provides
    fun provideRecentDocumentDao(db: LibreDatabase): RecentDocumentDao = db.recentDocumentDao()

    @Provides
    fun provideSessionJournalDao(db: LibreDatabase): SessionJournalDao = db.sessionJournalDao()

    @Provides
    @Singleton
    fun provideUserPreferencesDataStore(@ApplicationContext context: Context): DataStore<UserPreferences> {
        return DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            // A corrupt prefs file would otherwise throw on every read and crash the home screen
            // on each launch: start over from defaults instead.
            corruptionHandler = ReplaceFileCorruptionHandler { UserPreferences() },
            produceFile = { context.dataStoreFile("libre_user_preferences.json") },
        )
    }
}
