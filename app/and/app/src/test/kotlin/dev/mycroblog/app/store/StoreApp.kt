package dev.mycroblog.app.store

import android.app.Application
import androidx.work.Configuration
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dagger.Module
import dagger.Provides
import dagger.hilt.android.testing.CustomTestApplication
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import dev.mycroblog.core.data.HttpEngineModule
import dev.mycroblog.core.data.auth.AuthModule
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.RevocationScheduler
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.designsystem.drawEmojiInNoto
import io.ktor.client.engine.HttpClientEngine
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Singleton
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** What MycroblogApplication sets up, with the pictures of tools/shots/art in place of the network. */
open class StoreApplication :
    Application(),
    Configuration.Provider,
    SingletonImageLoader.Factory {
    override val workManagerConfiguration = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        drawEmojiInNoto(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(Art) }
        .eventListener(Art.Loading().also { Art.loading = it })
        .build()
}

@CustomTestApplication(StoreApplication::class)
interface StoreTestApplication

/** The pictures of the recording, `https://social.example/media/<name of a file of art/>.png`. */
object Art : Fetcher.Factory<Uri> {
    private val read = ConcurrentHashMap.newKeySet<String>()

    /** The pictures that the image loader of this scene has begun and not handed over. */
    @Volatile
    var loading = Loading()

    class Loading : EventListener() {
        private val running = AtomicInteger()

        val idle get() = running.get() == 0

        override fun onStart(request: ImageRequest) {
            running.incrementAndGet()
        }

        override fun onSuccess(request: ImageRequest, result: SuccessResult) {
            running.decrementAndGet()
        }

        override fun onError(request: ImageRequest, result: ErrorResult) {
            running.decrementAndGet()
        }

        override fun onCancel(request: ImageRequest) {
            running.decrementAndGet()
        }
    }

    fun hasRead(names: List<String>) = read.containsAll(names)

    fun forget() = read.clear()

    override fun create(data: Uri, options: coil3.request.Options, imageLoader: ImageLoader): Fetcher? {
        if (!data.toString().startsWith("${RecordedMy.ORIGIN}/media/")) return null
        val file = File(System.getProperty("mycroblog.art"), data.toString().substringAfterLast('/'))
        return Fetcher {
            read += file.nameWithoutExtension
            SourceFetchResult(ImageSource(file.toOkioPath(), FileSystem.SYSTEM), "image/png", DataSource.NETWORK)
        }
    }
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [HttpEngineModule::class])
object RecordedEngineModule {
    @Provides
    @Singleton
    fun httpClientEngine(): HttpClientEngine = RecordedMy.engine
}

/** The JVM has no Android Keystore: the tokens stay in memory. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [AuthModule::class])
object MemoryAuthModule {
    @Provides
    fun oauthConfig(): OAuthConfig = OAuthConfig.Default

    @Provides
    @Singleton
    fun oauthClient(engine: HttpClientEngine, config: OAuthConfig): OAuthClient = OAuthClient(engine, config)

    @Provides
    @Singleton
    fun tokenVault(): TokenVault = object : TokenVault {
        private val kept = ConcurrentHashMap<String, Tokens>()
        override suspend fun read(name: String) = kept[name]
        override suspend fun write(name: String, tokens: Tokens) = kept.set(name, tokens)
        override suspend fun delete(name: String) {
            kept.remove(name)
        }
        override suspend fun names() = kept.keys.toSet()
    }

    @Provides
    @Singleton
    fun revocationScheduler(): RevocationScheduler = RevocationScheduler {}
}
