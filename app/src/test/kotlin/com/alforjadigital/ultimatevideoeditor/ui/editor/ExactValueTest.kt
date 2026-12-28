package com.alforjadigital.ultimatevideoeditor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExactValueTest {
    @Test
    fun `numbers are read with either decimal mark, a sign and a unit`() {
        assertEquals(-350.0, ExactValue.parse("-350")!!, 0.0)
        assertEquals(12.5, ExactValue.parse("12,5")!!, 0.0)
        assertEquals(12.5, ExactValue.parse(" 12.5 ")!!, 0.0)
        assertEquals(40.0, ExactValue.parse("40 %")!!, 0.0)
        assertEquals(90.0, ExactValue.parse("90°")!!, 0.0)
        assertEquals(3.0, ExactValue.parse("+3 px")!!, 0.0)
        assertEquals(-7.0, ExactValue.parse("−7")!!, 0.0) // the typographic minus some keyboards give
        assertEquals(0.0, ExactValue.parse("0")!!, 0.0)
    }

    @Test
    fun `anything that is not one finite number is refused`() {
        for (bad in listOf("", "  ", "abc", "1,2,3", "1.2.3", "1,2.3", "--5", "px", "NaN", "Infinity", "5 5")) assertNull(bad, ExactValue.parse(bad))
    }

    @Test
    fun `values are shown without needless decimals`() {
        assertEquals("-350", ExactValue.format(-350.0))
        assertEquals("12.5", ExactValue.format(12.5))
        assertEquals("33.33", ExactValue.format(33.3333))
        assertEquals("0", ExactValue.format(-0.001))
    }
}
