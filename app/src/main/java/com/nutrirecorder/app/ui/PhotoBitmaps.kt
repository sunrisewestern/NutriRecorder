package com.nutrirecorder.app.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale

/** The subsample for a [srcW]×[srcH] photo shown at [reqPx] (longer side of the view, in pixels). */
fun photoSampleFor(srcW: Int, srcH: Int, reqPx: Int): Int {
    if (srcW <= 0 || srcH <= 0) return 1
    val need = reqPx.coerceAtLeast(1)
    var sample = 1
    while (minOf(srcW, srcH) / (sample * 2) >= need) sample *= 2
    return sample
}

/**
 * Photo files decoded at the size they are drawn: a power-of-two subsample that still leaves the
 * short side at least as many pixels as the view's longer side, so a cropped square stays sharp.
 * Photo files are never overwritten (new name per picture), so the cache never goes stale.
 */
object PhotoBitmaps {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** Pixel size of each photo read so far (files never change, so once is enough). */
    private val sizes = java.util.concurrent.ConcurrentHashMap<String, IntArray>()

    /** Width and height of photo file [path] (header only), or null when it can't be read. */
    fun size(path: String): IntArray? = sizes[path] ?: runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        intArrayOf(bounds.outWidth, bounds.outHeight).takeIf { it[0] > 0 && it[1] > 0 }
    }.getOrNull()?.also { sizes[path] = it }

    fun load(path: String, reqPx: Int): ImageBitmap? = runCatching {
        val (w, h) = size(path) ?: return null
        val sample = photoSampleFor(w, h, reqPx)
        val key = "$path@$sample"
        cache.get(key) ?: BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap()?.also { cache.put(key, it) }
    }.getOrNull()
}

/**
 * Photo file [path] drawn by [image] (given the decoded bitmap) inside a box laid out with [modifier];
 * the bitmap is decoded for that box's size. Nothing is drawn if the file can't be read.
 */
@Composable
fun SizedPhoto(path: String, modifier: Modifier, image: @Composable BoxWithConstraintsScope.(ImageBitmap) -> Unit) {
    // A missing or broken file takes no room, as before.
    if (remember(path) { PhotoBitmaps.size(path) } == null) return
    BoxWithConstraints(modifier) {
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val h = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
        val req = maxOf(w, h).takeIf { it > 0 } ?: 1080
        val bmp = remember(path, req) { PhotoBitmaps.load(path, req) }
        if (bmp != null) image(bmp)
    }
}

/** [SizedPhoto] filling its box, cropped. */
@Composable
fun CroppedPhoto(path: String, contentDescription: String?, modifier: Modifier) =
    SizedPhoto(path, modifier) { Image(it, contentDescription, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
