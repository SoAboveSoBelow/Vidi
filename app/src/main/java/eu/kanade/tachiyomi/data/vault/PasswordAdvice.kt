// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * Says which passwords would not hold, and offers one that would.
 *
 * An encrypted file can be copied and guessed at for as long as anyone likes, so what is
 * tried first is what matters: every list of leaked passwords, and what people make
 * out of them.
 */
@Inject
@SingleIn(AppScope::class)
class PasswordAdvice(private val context: Context) {

    // From SecLists (MIT licence): the ten thousand most used, and of the most used
    // million those long enough to be allowed here.
    private val guesses by lazy { PasswordGuesses(linesOf("vault/common_passwords.txt").toSet()) }

    // EFF's long word list for passphrases (CC BY 3.0), made for being told apart.
    private val words by lazy { linesOf("vault/words.txt") }

    suspend fun isEasyToGuess(password: String): Boolean =
        withContext(Dispatchers.Default) { guesses.areFewFor(password) }

    /** Six words, which is 77 bits: past anyone's guessing, and still something to remember. */
    suspend fun suggest(): String = withContext(Dispatchers.IO) {
        val random = SecureRandom()
        List(SUGGESTED_WORDS) { words[random.nextInt(words.size)] }.joinToString(" ")
    }

    private fun linesOf(asset: String): List<String> =
        context.assets.open(asset).bufferedReader().useLines { lines -> lines.filter(String::isNotEmpty).toList() }

    private companion object {
        const val SUGGESTED_WORDS = 6
    }
}

/** How a password is made of the pieces that guessing starts with. [common] is in lower case. */
internal class PasswordGuesses(private val common: Set<String>) {

    /**
     * Whether [password] is three such pieces or fewer. A piece is a common password, a
     * year, a run along the alphabet or the keyboard, or one character repeated, and any
     * other character is a piece by itself.
     */
    fun areFewFor(password: String): Boolean {
        val text = password.lowercase().filterNot { it in SEPARATORS }
        if (text in common) return true
        val unit = repeatedUnitOf(text)
        return piecesIn(unit) + (if (unit.length < text.length) 1 else 0) < ENOUGH_PIECES
    }

    private fun repeatedUnitOf(text: String): String {
        for (size in 1..text.length / 2) {
            if (text.length % size == 0 && text.indices.all { text[it] == text[it % size] }) return text.take(size)
        }
        return text
    }

    /** The fewest pieces that make up [text]. */
    private fun piecesIn(text: String): Int {
        val plain = text.map { SUBSTITUTES[it] ?: it }.joinToString("")
        val fewest = IntArray(text.length + 1)
        for (end in 1..text.length) {
            fewest[end] = fewest[end - 1] + 1
            for (start in maxOf(0, end - LONGEST_WORD)..end - 2) {
                if (fewest[start] + 1 < fewest[end] && isPiece(text, plain, start, end)) {
                    fewest[end] = fewest[start] + 1
                }
            }
        }
        return fewest[text.length]
    }

    private fun isPiece(text: String, plain: String, start: Int, end: Int): Boolean {
        val part = text.substring(start, end)
        return part.all { it == part[0] } ||
            end - start >= 3 && isRun(part) ||
            end - start >= 4 && (part in common || plain.substring(start, end) in common) ||
            YEAR.matches(part)
    }

    private fun isRun(part: String): Boolean {
        val step = part[1] - part[0]
        if ((step == 1 || step == -1) && part.zipWithNext().all { (a, b) -> b - a == step }) return true
        return ROWS.any { part in it }
    }

    private companion object {
        const val ENOUGH_PIECES = 4
        const val LONGEST_WORD = 24
        const val SEPARATORS = " -_."
        val YEAR = Regex("(19|20)\\d\\d")
        val SUBSTITUTES = mapOf(
            '0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's', '!' to 'i',
        )
        val ROWS = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm", "!@#$%^&*()", "1qaz2wsx3edc4rfv5tgb6yhn")
            .flatMap { listOf(it, it.reversed()) }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
