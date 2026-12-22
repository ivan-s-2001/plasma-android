package app.plasmatv.tv

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import app.plasmatv.tv.data.services.TmdbImageCachePolicy
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.playback.artworkMemoryBudgetBytes
import app.plasmatv.tv.playback.constrainedTv

class PlasmaApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    private lateinit var syncLifecycle: app.plasmatv.tv.data.sync.SyncAndroidLifecycle

    override fun onCreate() {
        super.onCreate()
        // A future :torrent service process must not start sync, Room or the LAN remote twice.
        if (getProcessName() != packageName) return
        container = AppContainer(this)
        syncLifecycle = app.plasmatv.tv.data.sync.SyncAndroidLifecycle(this, container.sync)
    }

    /** Bounded image caches: posters are decoded at display size by Coil. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(TmdbImageCachePolicy(container::currentTmdbImageRoute))
                add(OkHttpNetworkFetcherFactory(callFactory = { container.tmdbImages }))
            }
            .memoryCache {
                MemoryCache.Builder().maxSizeBytes(
                    artworkMemoryBudgetBytes(Runtime.getRuntime().maxMemory(), constrainedTv(this)),
                ).build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("images"))
                    .maxSizeBytes(150L * 1024 * 1024)
                    .build()
            }
            .build()
}
