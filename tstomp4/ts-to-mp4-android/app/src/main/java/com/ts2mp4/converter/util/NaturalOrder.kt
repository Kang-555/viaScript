package com.ts2mp4.converter.util

import com.ts2mp4.converter.model.SourceItem
import java.math.BigInteger

object NaturalOrder {
    private val tokenPattern = Regex("\\d+|\\D+")

    val fileNameComparator: Comparator<String> = Comparator { left, right -> compare(left, right) }

    fun sort(items: List<SourceItem>): List<SourceItem> = items
        .withIndex()
        .sortedWith { left, right ->
            val natural = compare(left.value.name, right.value.name)
            if (natural != 0) natural else left.index.compareTo(right.index)
        }
        .mapIndexed { index, indexed -> indexed.value.copy(order = index) }

    fun compare(left: String, right: String): Int {
        val leftTokens = tokenPattern.findAll(left).map { it.value }.toList()
        val rightTokens = tokenPattern.findAll(right).map { it.value }.toList()
        val length = minOf(leftTokens.size, rightTokens.size)
        for (index in 0 until length) {
            val a = leftTokens[index]
            val b = rightTokens[index]
            val bothNumbers = a.firstOrNull()?.isDigit() == true && b.firstOrNull()?.isDigit() == true
            val comparison = if (bothNumbers) {
                BigInteger(a).compareTo(BigInteger(b))
            } else {
                a.compareTo(b, ignoreCase = true)
            }
            if (comparison != 0) return comparison
        }
        return leftTokens.size.compareTo(rightTokens.size)
    }
}
