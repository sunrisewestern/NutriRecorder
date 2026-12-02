package com.nutrirecorder.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarcodeInputTest {
    @Test fun typedNumbersKeepOnlyTheDigits() {
        assertEquals("3017620422003", normalizeBarcode(" 3017 6204-22003 "))
        assertEquals("01234565", normalizeBarcode("01234565")) // EAN-8 / UPC-E
        assertEquals("012345678905", normalizeBarcode("0 12345 67890 5")) // UPC-A
    }

    @Test fun rejectsWhatIsNotABarcode() {
        assertNull(normalizeBarcode(""))
        assertNull(normalizeBarcode("12345")) // too short
        assertNull(normalizeBarcode("123456789012345")) // too long
        assertNull(normalizeBarcode("30176204220O3")) // a letter O
    }
}
