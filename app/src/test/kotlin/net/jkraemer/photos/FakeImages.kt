package net.jkraemer.photos

import coil3.ImageLoader
import coil3.ColorImage
import coil3.Image
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.intercept.Interceptor
import coil3.request.ImageRequest
import coil3.test.FakeImageLoaderEngine
import org.robolectric.RuntimeEnvironment

/**
 * Makes every image request resolve to a solid [width]x[height] image (or
 * [image]), so screens lay out like on a device without decoding real media.
 * Requests for a key of [images] get its value instead. Each request is
 * added to [requests], for tests of what a screen loads.
 */
@OptIn(DelicateCoilApi::class)
fun useFakeImages(
    width: Int = 400,
    height: Int = 300,
    requests: MutableList<ImageRequest> = mutableListOf(),
    image: Image = ColorImage(color = 0xFF808080.toInt(), width = width, height = height),
    images: Map<Any, Image> = emptyMap(),
) {
    val recorder = Interceptor { chain ->
        synchronized(requests) { requests += chain.request }
        chain.proceed()
    }
    val engine = FakeImageLoaderEngine.Builder()
        .apply { images.forEach { (data, result) -> intercept(data, result) } }
        .default(image)
        .build()
    SingletonImageLoader.setUnsafe(
        ImageLoader.Builder(RuntimeEnvironment.getApplication()).components { add(recorder); add(engine) }.build(),
    )
}
