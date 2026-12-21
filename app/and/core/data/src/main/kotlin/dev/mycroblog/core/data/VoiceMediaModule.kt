package dev.mycroblog.core.data

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.model.VoiceMediaFactory
import javax.inject.Singleton
import okhttp3.OkHttpClient
import org.webrtc.PeerConnectionFactory

@Module
@InstallIn(SingletonComponent::class)
object VoiceMediaModule {
    @Provides
    @Singleton
    fun factory(@ApplicationContext context: Context): VoiceMediaFactory {
        // Load the native library only when joining the first room, never on the app's startup path.
        val sockets by lazy {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions(),
            )
            OkHttpClient.Builder().followRedirects(
                false,
            ).followSslRedirects(false).retryOnConnectionFailure(false).build()
        }
        return VoiceMediaFactory { VoiceMediaEngine(context, sockets) }
    }
}
