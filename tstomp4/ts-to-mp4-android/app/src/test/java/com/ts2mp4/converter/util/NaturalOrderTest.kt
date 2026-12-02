package com.ts2mp4.converter.util

import com.ts2mp4.converter.model.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Test

class NaturalOrderTest {
    @Test
    fun numericSegmentsAreSortedByValue() {
        val names = listOf("clip10.ts", "clip2.ts", "clip1.ts")
        assertEquals(listOf("clip1.ts", "clip2.ts", "clip10.ts"), names.sortedWith(NaturalOrder.fileNameComparator))
    }

    @Test
    fun equalNaturalKeysKeepInputOrder() {
        val items = listOf(
            SourceItem("a", "clip01.ts", 1, 0),
            SourceItem("b", "clip1.ts", 1, 1),
        )
        assertEquals(listOf("a", "b"), NaturalOrder.sort(items).map { it.uri })
    }

    @Test
    fun numericPaddingAndCaseVariantsKeepSelectionOrder() {
        val names = listOf("clip1.ts", "clip01.ts", "CLIP001.TS")
        assertEquals(names, names.sortedWith(NaturalOrder.fileNameComparator))
    }
}
