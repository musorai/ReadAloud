package org.readaloud.app.ui.components

internal fun monogramOf(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.isEmpty() -> "?"
        parts.size >= 2 -> (parts[0].take(1) + parts[1].take(1)).uppercase()
        else -> parts[0].take(2).uppercase()
    }
}
