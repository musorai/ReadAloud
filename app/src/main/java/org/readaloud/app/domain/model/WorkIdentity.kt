package org.readaloud.app.domain.model

/**
 * The shared title+author matcher for tracked-work availability (review
 * remediation F8.7, finding M44). One implementation serves both consumers:
 * the bounded scanner recheck, which decides whether a discovery hit is a
 * recording of the tracked work, and `WorkViewModel`, which grounds the
 * availability verdict in the same identity rule.
 *
 * Matching is deliberately conservative - a false "found" claim sends the
 * listener to a wrong recording, a missed one only delays the update:
 *
 * - Titles must match after normalisation (case, whitespace).
 * - When BOTH authors are known, they must match too: "Dune" by Herbert and a
 *   homonymous title by another author are different works (M44's false
 *   merge). No fuzzy author similarity - a name spelled differently is not
 *   proven to be the same person.
 * - When either author is unknown (a tracked work can be tracked without an
 *   author; some catalogue cards omit it), the title match stands: an absent
 *   author cannot disprove the identity.
 */
object WorkIdentity {

    fun matches(
        workTitle: String,
        workAuthor: String?,
        candidateTitle: String,
        candidateAuthor: String?,
    ): Boolean {
        if (normalizeTitle(workTitle) != normalizeTitle(candidateTitle)) return false
        val workAuthorName = workAuthor?.trim().orEmpty()
        val candidateAuthorName = candidateAuthor?.trim().orEmpty()
        if (workAuthorName.isEmpty() || candidateAuthorName.isEmpty()) return true
        return normalizeName(workAuthorName) == normalizeName(candidateAuthorName)
    }

    /** Titles compare case- and whitespace-insensitively. */
    fun normalizeTitle(title: String): String =
        title.lowercase().trim().replace(WHITESPACE, " ")

    private fun normalizeName(name: String): String =
        name.lowercase().trim().replace(WHITESPACE, " ")

    private val WHITESPACE = Regex("\\s+")
}
