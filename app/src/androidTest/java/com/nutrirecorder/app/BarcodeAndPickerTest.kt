package com.nutrirecorder.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.ui.LibrarySort
import com.nutrirecorder.app.ui.MealEditorContent
import com.nutrirecorder.app.ui.SearchState
import com.nutrirecorder.app.ui.readBarcode
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Barcodes read from pictures (ML Kit via Play services) and sorting in the meal editor's ingredient picker. */
@RunWith(AndroidJUnit4::class)
class BarcodeAndPickerTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** An EAN-13 barcode drawn as a PNG, like a photo or screenshot of a package. */
    private fun ean13Picture(code: String): File {
        val l = listOf("0001101", "0011001", "0010011", "0111101", "0100011", "0110001", "0101111", "0111011", "0110111", "0001011")
        val r = l.map { p -> p.map { if (it == '0') '1' else '0' }.joinToString("") }
        val g = r.map { it.reversed() }
        val parity = listOf("LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG", "LGGLLG", "LGGGLG", "LGLGLG", "LGLGGL", "LGGLGL")[code[0] - '0']
        val bits = buildString {
            append("101")
            for (i in 1..6) append(if (parity[i - 1] == 'L') l[code[i] - '0'] else g[code[i] - '0'])
            append("01010")
            for (i in 7..12) append(r[code[i] - '0'])
            append("101")
        }
        val module = 6
        val quiet = 15 * module
        val bmp = Bitmap.createBitmap(bits.length * module + 2 * quiet, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { drawColor(Color.WHITE) }
        val black = Paint().apply { color = Color.BLACK }
        bits.forEachIndexed { i, b -> if (b == '1') canvas.drawRect((quiet + i * module).toFloat(), 30f, (quiet + (i + 1) * module).toFloat(), 330f, black) }
        val f = File(context.cacheDir, "test_barcode_$code.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    @Test fun readsABarcodeFromAPicture() {
        val f = ean13Picture("4006381333931")
        try {
            assertEquals("4006381333931", runBlocking { readBarcode(context, Uri.fromFile(f)) })
        } finally {
            f.delete()
        }
    }

    @Test fun aPictureWithoutABarcodeGivesNothing() {
        val f = File(context.cacheDir, "test_no_barcode.png")
        Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 120, 40)) }
            .let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        try {
            assertNull(runBlocking { readBarcode(context, Uri.fromFile(f)) })
        } finally {
            f.delete()
        }
    }

    @Test fun ingredientPickerSortsMyFoods() {
        val foods = listOf(
            FoodEntity(id = 1, name = "Cherry", nutrients = Nutrients(63.0), createdAt = 2_000),
            FoodEntity(id = 2, name = "apple", nutrients = Nutrients(52.0), createdAt = 1_000),
            FoodEntity(id = 3, name = "Banana", nutrients = Nutrients(89.0), createdAt = 3_000),
        )
        rule.setContent {
            NutriRecorderTheme {
                val items = remember { mutableStateListOf<MealItemEntity>() }
                var sort by remember { mutableStateOf(LibrarySort()) }
                MealEditorContent(null, items, SearchState(), foods, {}, {}, {}, onSave = { _, _ -> }, onDelete = {}, sort = sort, onSort = { sort = it })
            }
        }
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("add_ingredient"))
        rule.onNodeWithTag("add_ingredient").performClick()

        fun assertOrder(vararg ids: Long) {
            rule.waitForIdle()
            val tops = ids.map { rule.onNodeWithTag("food_${it}_null").fetchSemanticsNode().boundsInRoot.top }
            assertEquals("order of ${ids.toList()}", tops.sorted(), tops)
        }
        fun pick(key: String) {
            rule.onNodeWithTag("sort_button").performClick()
            rule.onNodeWithTag("sort_$key").performClick()
        }
        assertOrder(1, 2, 3) // Recently used: as given
        pick("NAME")
        assertOrder(2, 3, 1)
        pick("CREATED")
        assertOrder(3, 1, 2)
    }
}
