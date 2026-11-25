package com.example.data.pdf

/**
 * Shared 1-based PDF page range parser used across Organizer, Split,
 * External PDF Insertion, Watermarking, and Page Numbering.
 *
 * Accepts inputs such as:
 * - "" or "all" -> every page 0 until totalPages
 * - "1-3, 5, 8-end" -> [0, 1, 2, 4, 7..totalPages-1]
 */
object PdfPageRangeParser {

    fun parseIndices(rangeSpec: String, totalPages: Int): Set<Int> {
        return parseOrderedIndices(rangeSpec, totalPages).toSet()
    }

    fun parseOrderedIndices(rangeSpec: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = rangeSpec.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            return (0 until totalPages).toList()
        }

        val result = mutableListOf<Int>()
        val tokens = trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (token in tokens) {
            if (token.contains('-')) {
                val parts = token.split('-').map { it.trim() }
                if (parts.size == 2) {
                    val startNum = parseEndpoint(parts[0], totalPages)
                    val endNum = parseEndpoint(parts[1], totalPages)
                    if (startNum != null && endNum != null && startNum in 1..totalPages && endNum in 1..totalPages) {
                        val range = if (startNum <= endNum) (startNum..endNum) else (startNum downTo endNum)
                        for (page1Based in range) {
                            result.add(page1Based - 1)
                        }
                    }
                }
            } else {
                val single = parseEndpoint(token, totalPages)
                if (single != null && single in 1..totalPages) {
                    result.add(single - 1)
                }
            }
        }
        return result
    }

    fun parseGroups(rangeSpec: String, totalPages: Int): List<List<Int>> {
        if (totalPages <= 0) return emptyList()
        val trimmed = rangeSpec.trim()
        if (trimmed.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Int>>()
        val tokens = trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (token in tokens) {
            if (token.contains('-')) {
                val parts = token.split('-').map { it.trim() }
                if (parts.size == 2) {
                    val startNum = parseEndpoint(parts[0], totalPages)
                    val endNum = parseEndpoint(parts[1], totalPages)
                    if (startNum != null && endNum != null && startNum in 1..totalPages && endNum in 1..totalPages) {
                        val range = if (startNum <= endNum) (startNum..endNum) else (startNum downTo endNum)
                        val group = range.map { it - 1 }
                        if (group.isNotEmpty()) groups.add(group)
                    }
                }
            } else {
                val single = parseEndpoint(token, totalPages)
                if (single != null && single in 1..totalPages) {
                    groups.add(listOf(single - 1))
                }
            }
        }
        return groups
    }

    fun isValidSpec(rangeSpec: String, totalPages: Int): Boolean {
        if (totalPages <= 0) return false
        val trimmed = rangeSpec.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) return true
        val tokens = trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        return tokens.all { token ->
            if (token.contains('-')) {
                val parts = token.split('-').map { it.trim() }
                if (parts.size != 2) return@all false
                val startNum = parseEndpoint(parts[0], totalPages)
                val endNum = parseEndpoint(parts[1], totalPages)
                startNum != null && endNum != null && startNum in 1..totalPages && endNum in 1..totalPages
            } else {
                val p = parseEndpoint(token, totalPages)
                p != null && p in 1..totalPages
            }
        }
    }

    private fun parseEndpoint(token: String, totalPages: Int): Int? {
        if (token.equals("end", ignoreCase = true) || token.equals("last", ignoreCase = true)) {
            return totalPages
        }
        return token.toIntOrNull()?.takeIf { it >= 1 }
    }
}
