package com.nutrirecorder.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.ui.PhotoBitmaps
import com.nutrirecorder.app.ui.Photos
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Library thumbnails are stored large enough for the preview and decoded no smaller than they are drawn. */
@RunWith(AndroidJUnit4::class)
class PhotoResolutionTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun jpeg(w: Int, h: Int): File = File.createTempFile("photo_res", ".jpg", ctx.cacheDir).also { f ->
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
    }

    @Test fun thumbnailsKeep1080PixelsOnTheLongSide() = runBlocking {
        val src = jpeg(3000, 2000)
        val thumb = File(Photos.thumbnail(ctx, Uri.fromFile(src)))
        try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(thumb.path, o)
            assertEquals(1080, maxOf(o.outWidth, o.outHeight))
        } finally { src.delete(); thumb.delete() }
    }

    @Test fun smallViewsGetAtLeastTheirPixelSize() {
        val f = jpeg(480, 360)
        try {
            val bmp = PhotoBitmaps.load(f.path, 132)!!
            assertTrue("short side ${minOf(bmp.width, bmp.height)} < 132", minOf(bmp.width, bmp.height) >= 132)
        } finally { f.delete() }
    }
}
