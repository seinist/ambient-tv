package com.ambient.tv.games.metadata

/** Release tags are flat bracket pairs. Walk indices, not recursive regex groups or shrinking strings. */
internal object GameMetadataTitleEdges {
    private fun asciiSpace(c: Char): Boolean = c == ' ' || c in '\t'..'\r'
    private fun bracket(c: Char): Boolean = c == '(' || c == ')' || c == '[' || c == ']'
    private fun skipSpace(value: String, from: Int, end: Int): Int {
        var index = from
        while (index < end && asciiSpace(value[index])) index++
        return index
    }

    private fun prefix(value: String, from: Int, end: Int): Int {
        if (from >= end) return from
        val close = when (value[from]) { '(' -> ')'; '[' -> ']'; else -> return from }
        var index = from + 1
        while (index < end && !bracket(value[index])) index++
        if (index == end || value[index] != close) return from
        index = skipSpace(value, index + 1, end)
        if (index < end && value[index] in "-_.") index++
        return skipSpace(value, index, end)
    }

    private fun leadingEnd(value: String): Int {
        var start = 0
        while (true) {
            val next = prefix(value, start, value.length)
            if (next == start) return start
            start = next
        }
    }

    fun stripLeading(value: String): String = value.substring(leadingEnd(value))

    fun stripDsNumber(value: String): String {
        val start = leadingEnd(value)
        var index = start
        while (index < value.length && value[index] in '0'..'9' && index - start < 6) index++
        if (index - start !in 4..5) return value
        index = skipSpace(value, index, value.length)
        if (index == value.length || value[index] !in "-_.") return value
        index = skipSpace(value, index + 1, value.length)
        if (index == value.length) return value
        return value.substring(0, start) + value.substring(index)
    }

    fun searchName(value: String): String {
        var start = 0
        var end = value.length
        while (start < end && value[start].isWhitespace()) start++
        while (end > start && value[end - 1].isWhitespace()) end--
        val originalStart = start
        val originalEnd = end
        while (start < end) {
            val next = prefix(value, start, end)
            if (next == start) break
            start = next
            while (start < end && value[start].isWhitespace()) start++
        }
        while (end > start) {
            val open = when (value[end - 1]) { ')' -> '('; ']' -> '['; else -> break }
            var index = end - 2
            while (index >= start && !bracket(value[index])) index--
            if (index < start || value[index] != open) break
            end = index
            while (end > start && value[end - 1].isWhitespace()) end--
        }
        return if (start == end) value.substring(originalStart, originalEnd) else value.substring(start, end)
    }
}
