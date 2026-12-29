package com.libreproject.feature.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FontSizeInputTest {
    @Test
    fun sizesAreTakenInTenthsOfAPoint() {
        assertEquals(10.5, parseFontSize(" 10.5 ")!!, 0.0)
        assertEquals(10.5, parseFontSize("10,5")!!, 0.0)
        assertEquals(11.3, parseFontSize("11.27")!!, 0.0)
        listOf("", "abc", "0", "0.9", "1000", "-3", "NaN").forEach { assertNull(it, parseFontSize(it)) }
    }
}
