package com.kairo.reader.core.rsvp.analysis

import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.RsvpLanguagePolicy

/** One conservative decision shared by grouping, thought metadata, and timing. */
internal object RsvpPhraseBoundaries {
    fun annotate(tokens: List<Token>, language: RsvpLanguagePolicy): List<Token> =
        tokens.mapIndexed { index, token ->
            val boundary = isBoundary(tokens, index, language)
            if (token.isClauseBoundary == boundary) token else token.copy(isClauseBoundary = boundary)
        }

    fun isBoundary(tokens: List<Token>, index: Int, language: RsvpLanguagePolicy): Boolean =
        language == RsvpLanguagePolicy.ENGLISH && tokens[index].type == TokenType.WORD && startsClause(tokens, index)

    /** Lighter than a clause. Require enough continuous prose on both sides of the join. */
    fun startsBreathGroup(tokens: List<Token>, index: Int, start: Int): Boolean {
        if (index - start < MIN_INTRO_WORDS) return false
        val word = normalizeWord(tokens[index].text)
        val previous = tokens[index - 1]
        if (previous.type != TokenType.WORD || isFunctionWord(normalizeWord(previous.text))) return false
        if (word in SUBJECTS) return RsvpEnglishSyntax.completesIntroduction(tokens, start, index)
        if (word == "and") return RsvpEnglishSyntax.continuesAction(tokens, start, index)
        if (word !in LOCATION_LEADS || index - start < MIN_LEAD_WORDS) return false
        if (tokens.getOrNull(index + 1)?.text?.lowercase() !in DETERMINERS) return false
        return (index - MIN_LEAD_WORDS until index + MIN_TRAILING_WORDS).all { cursor ->
            tokens.getOrNull(cursor)?.type == TokenType.WORD && (cursor <= index || !startsClause(tokens, cursor))
        }
    }

    private fun startsClause(tokens: List<Token>, index: Int): Boolean {
        val word = normalizeWord(tokens[index].text)
        val previous = tokens.getOrNull(index - 1)?.takeIf { it.type == TokenType.WORD }?.text?.let(::normalizeWord)
        val next = tokens.getOrNull(index + 1)?.takeIf { it.type == TokenType.WORD }?.text?.let(::normalizeWord)
        val afterNext = tokens.getOrNull(index + 2)?.takeIf { it.type == TokenType.WORD }?.text?.let(::normalizeWord)
        if ("$previous $word" in CONNECTED_LEADS) return false
        if (word in CLEAR_CLAUSE_STARTERS) return true
        if (previous == null || next == null) return false
        if ("$word $next" in PAIRED_CLAUSE_STARTERS) return true
        return when (word) {
            "that" ->
                next in SUBJECTS ||
                    RsvpEnglishSyntax.predicateAfterSubject(tokens, index + 1) != null ||
                    (next in FINITE_AUXILIARIES && previous !in COMPLEMENT_VERBS)
            "who", "whom", "whose", "which" -> previous !in COMPLEMENT_VERBS && previous !in PREPOSITIONS
            in TEMPORAL_STARTERS ->
                next in SUBJECTS ||
                    RsvpEnglishSyntax.predicateAfterSubject(tokens, index + 1) != null ||
                    next in VERBAL_PARTICIPLES ||
                    (next.endsWith("ing") && next.length > MIN_PARTICIPLE_LENGTH && afterNext in OBJECT_LEADS)
            in COORDINATORS -> {
                val lead = index - 2
                // "My sister and I" has a shared predicate. "We left and I returned" has two.
                val sharedSubject = word == "and" &&
                    next == "i" &&
                    tokens.getOrNull(lead)?.text?.lowercase() in DETERMINERS &&
                    tokens.getOrNull(lead - 1)?.type != TokenType.WORD
                !sharedSubject &&
                    tokens.getOrNull(lead)?.type == TokenType.WORD &&
                    (next in SUBJECTS || RsvpEnglishSyntax.predicateAfterSubject(tokens, index + 1) != null)
            }
            else -> false
        }
    }

    private const val MIN_INTRO_WORDS = 4
    private const val MIN_LEAD_WORDS = 6
    private const val MIN_TRAILING_WORDS = 4
    private val LOCATION_LEADS = setOf(
        "across", "along", "around", "behind", "beneath", "beyond", "inside", "into", "near", "outside",
        "over", "through", "towards", "toward", "under", "within", "from", "with", "in", "on", "at",
    )
    private val DETERMINERS = setOf("a", "an", "the", "my", "your", "his", "her", "our", "their")
    private const val MIN_PARTICIPLE_LENGTH = 4
    private val SUBJECTS = setOf("i", "you", "he", "she", "it", "we", "they", "there")
    private val FINITE_AUXILIARIES = setOf("is", "was", "were", "has", "had", "can", "could", "will", "would")
    private val COMPLEMENT_VERBS = setOf("know", "knew", "ask", "asked", "wonder", "wondered", "say", "said", "think", "thought")
    private val PREPOSITIONS = setOf("of", "to", "for", "from", "with", "about", "at", "by", "in", "on")
    private val CONNECTED_LEADS = setOf("even though", "as though", "as if", "so that", "such that", "now that", "in that")
    private val PAIRED_CLAUSE_STARTERS = setOf("even though", "as though", "as if", "so that", "now that")
    private val VERBAL_PARTICIPLES = setOf("leaving", "arriving", "speaking", "eating", "sleeping", "returning", "starting", "finishing")
    private val OBJECT_LEADS = setOf("a", "an", "the", "my", "your", "his", "her", "our", "their", "it", "them")
    private val TEMPORAL_STARTERS = setOf("when", "where", "whether", "while", "since", "before", "after", "until")
    private val COORDINATORS = setOf("and", "but", "or", "yet", "so")
    private val CLEAR_CLAUSE_STARTERS = setOf(
        "because", "although", "though", "unless", "if", "whereas", "however", "therefore", "moreover",
        "furthermore", "nevertheless", "meanwhile", "otherwise", "hence", "thus", "consequently", "accordingly",
    )
}
