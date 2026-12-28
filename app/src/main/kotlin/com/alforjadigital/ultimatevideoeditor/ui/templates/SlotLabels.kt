package com.alforjadigital.ultimatevideoeditor.ui.templates

import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.R

/** "1 slot", "5 slots": the count noun agrees with the number. */
internal fun slotCountLabel(count: Int): UiText = UiText.plural(R.plurals.ed_s3_slots, count)
