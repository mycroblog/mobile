package dev.mycroblog.core.data.auth

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.engine.HttpClientEngine
import javax.inject.Singleton

/**
 * The parts of signing in that a test may replace (`@TestInstallIn(replaces = [AuthModule::class])`): the app's OAuth
 * client, the vault of the tokens, and the scheduler of revocations.
 */
@Module
@InstallIn(SingletonComponent::class)
object AuthModule {
    @Provides
    fun oauthConfig(): OAuthConfig = OAuthConfig.Default

    @Provides
    @Singleton
    fun oauthClient(engine: HttpClientEngine, config: OAuthConfig): OAuthClient = OAuthClient(engine, config)

    @Provides
    @Singleton
    fun tokenVault(@ApplicationContext context: Context): TokenVault = KeystoreTokenVault(context)

    @Provides
    @Singleton
    fun revocationScheduler(@ApplicationContext context: Context): RevocationScheduler =
        WorkManagerRevocationScheduler(context)
}
