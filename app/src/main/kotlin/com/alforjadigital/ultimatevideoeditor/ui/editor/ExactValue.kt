package com.alforjadigital.ultimatevideoeditor.ui.editor

/**
 * Reads a number typed into an inspector value ("-350", "12,5", "40 %", "90°", "+3 px"): a comma or a point as the decimal mark, an
 * optional sign and an optional unit after it. Null when it is not a finite number, so the field can say so instead of guessing.
 */
internal object ExactValue {
    private val UNITS = listOf("px", "%", "°", "deg", "x")

    fun parse(text: String): Double? {
        var t = text.trim().lowercase().replace('−', '-')
        for (unit in UNITS) if (t.endsWith(unit)) { t = t.removeSuffix(unit).trim(); break }
        if (t.startsWith("+")) t = t.substring(1)
        if (t.isEmpty() || t.count { it == ',' || it == '.' } > 1) return null
        return t.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** How a value is shown in the field: whole numbers without a decimal part, others with up to two decimals. */
    fun format(value: Double): String {
        val rounded = Math.round(value * 100) / 100.0
        return if (rounded == Math.rint(rounded)) rounded.toLong().toString() else rounded.toString()
    }
}
