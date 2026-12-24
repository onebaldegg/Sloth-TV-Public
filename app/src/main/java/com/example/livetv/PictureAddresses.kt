package com.example.livetv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.intercept.Interceptor
import coil.request.ImageResult
import com.example.livetv.playback.PlaybackUrls

/** Channel logos and posters come from the provider: addresses of local files or other apps' content are refused. */
class PictureAddresses(private val app: Application) : ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(app)
        .components { add(Guard()) }
        .build()

    private class Guard : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val data = chain.request.data
            val bad = (data is String && !PlaybackUrls.allowed(data, recording = false)) ||
                (data is android.net.Uri && !PlaybackUrls.allowed(data.toString(), recording = false))
            return if (bad) chain.proceed(chain.request.newBuilder().data(null).build()) else chain.proceed(chain.request)
        }
    }
}
