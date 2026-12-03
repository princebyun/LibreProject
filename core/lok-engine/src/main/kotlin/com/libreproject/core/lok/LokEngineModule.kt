package com.libreproject.core.lok

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class LokEngineModule {

    @Binds
    @Singleton
    abstract fun bindLokNativeBackend(impl: NativeLokBridge): LokNativeBackend

    @Binds
    @Singleton
    abstract fun bindLokEngineGateway(impl: DefaultLokEngineGateway): LokEngineGateway
}
