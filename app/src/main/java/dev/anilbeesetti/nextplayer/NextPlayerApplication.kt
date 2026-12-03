package dev.anilbeesetti.nextplayer

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dev.anilbeesetti.nextplayer.aisubs.AiSubtitleProviderImpl
import dev.anilbeesetti.nextplayer.aisubs.batch.AiBatchManager
import dev.anilbeesetti.nextplayer.core.common.AiBatchBridge
import dev.anilbeesetti.nextplayer.core.common.Logger
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import dev.anilbeesetti.nextplayer.core.data.repository.NetworkConnectionRepository
import dev.anilbeesetti.nextplayer.core.media.network.keys.SshKeyStore
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.core.annotation.KoinApplication
import org.koin.core.qualifier.named
import org.koin.plugin.module.dsl.startKoin

@KoinApplication(modules = [AppModule::class])
class NextPlayerApplication :
    Application(),
    SingletonImageLoader.Factory {

    private val imageLoader: ImageLoader by inject()

    private val networkConnectionRepository: NetworkConnectionRepository by inject()

    private val sshKeyStore: SshKeyStore by inject()

    private val applicationScope: CoroutineScope by inject(
        qualifier = named(DiQualifiers.APPLICATION_SCOPE),
    )

    override fun onCreate() {
        super.onCreate()
        startKoin<NextPlayerApplication> {
            allowOverride(override = false)
            androidContext(androidContext = this@NextPlayerApplication)
        }
        // AI subtitles: engine lives in :app, the player UI only sees the AiSubtitleProvider interface.
        dev.anilbeesetti.nextplayer.aisubs.AiLog.init(this)
        dev.anilbeesetti.nextplayer.aisubs.AiLog.i("app start")
        AiSubtitleHook.provider = AiSubtitleProviderImpl(this)
        // Library multi-select -> background AI queue (feature:videopicker only knows the bridge).
        AiBatchBridge.enqueue = { items ->
            val manager = AiBatchManager.get(this)
            items.forEach { (uri, name) ->
                manager.enqueue(
                    uri,
                    name,
                )
            }
        }
        applicationScope.launch {
            runCatching {
                initializeSshKeyStore(
                    repository = networkConnectionRepository,
                    sshKeyStore = sshKeyStore,
                )
            }.onFailure { error ->
                Logger.logError(
                    tag = TAG,
                    message = "Couldn't reconcile SSH keys: ${error.message}",
                )
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader

    private companion object {
        const val TAG = "NextPlayerApplication"
    }
}
