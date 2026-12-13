package com.kairo.reader.core.rsvp.analysis

import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType

/** Bounded evidence for English clauses, with no guessed boundary when the pattern is ambiguous. */
internal object RsvpEnglishSyntax {
    fun predicateAfterSubject(tokens: List<Token>, start: Int): Int? {
        val first = tokens.getOrNull(start)?.takeIf { it.type == TokenType.WORD } ?: return null
        val word = normalizeWord(first.text)
        if (word in SUBJECT_PRONOUNS) return (start + 1).takeIf { isFiniteVerb(tokens.wordAt(it)) }
        val named = word !in DETERMINERS && first.text.firstOrNull()?.isUpperCase() == true
        if (!named && word !in DETERMINERS) return null
        for (index in start + 1..start + MAX_SUBJECT_WORDS) {
            val candidate = tokens.wordAt(index) ?: return null
            if (index > start + 1 || named) {
                if (isFiniteVerb(candidate) && predicateContinuation(tokens, index, named)) return index
            }
            if (candidate in SUBJECT_STOPS || (named && tokens[index].text.firstOrNull()?.isUpperCase() != true)) return null
        }
        return null
    }

    fun completesIntroduction(tokens: List<Token>, start: Int, index: Int): Boolean {
        val subject = when (tokens.wordAt(start)) {
            "as" -> if (tokens.wordAt(start + 1) == "soon" && tokens.wordAt(start + 2) == "as") start + AS_SOON_AS_WORDS else return false
            in INTRODUCTIONS -> start + 1
            else -> return false
        }
        if (tokens.wordAt(index + 1) !in PERCEPTION_VERBS && predicateAfterSubject(tokens, index) == null) return false
        val predicate = predicateAfterSubject(tokens, subject)
            ?: return tokens.wordAt(index - 1)?.let(::isLexicalPast) == true
        if (predicate >= index || index - predicate > MAX_INTRO_TAIL) return false
        return (predicate + 1 until index).all { position -> tokens.wordAt(position)?.let { it !in INTRO_STOPS } == true }
    }

    fun continuesAction(tokens: List<Token>, start: Int, index: Int): Boolean {
        val action = tokens.wordAt(index + 1) ?: return false
        val objectStart = index + 2
        if (!isLexicalPast(action) || tokens.wordAt(objectStart) !in VERB_FOLLOWERS || tokens.wordAt(objectStart + 1) == null) return false
        val first = predicateAfterSubject(tokens, start) ?: return false
        return first < index && isLexicalPast(normalizeWord(tokens[first].text))
    }

    /** Match both sides of "not the train but the bus" or "red doors, not blue doors". */
    fun contrastTargets(tokens: List<Token>, start: Int): Set<Int> = buildSet {
        for (index in start until tokens.size) {
            if (tokens.wordAt(index) != "not") continue
            val target = tokens.contentAfter(index) ?: continue
            val other = tokens.otherAlternative(index, target) ?: continue
            val word = tokens.wordAt(other)
            if (word != null && !isFunctionWord(word) && word != tokens.wordAt(target)) {
                add(target)
                add(other)
            }
        }
    }

    private fun List<Token>.otherAlternative(index: Int, target: Int): Int? {
        val after = target + if (getOrNull(target + 1)?.text == ",") 2 else 1
        if (wordAt(after) == "but") return contentAfter(after)
        if (getOrNull(index - 1)?.text != ",") return null
        val last = index - 2
        return if (wordAt(last) != null && wordAt(last) == wordAt(target + 1)) last - 1 else last
    }

    private fun List<Token>.contentAfter(index: Int): Int? {
        val target = index + if (wordAt(index + 1) in DETERMINERS) 2 else 1
        val word = wordAt(target) ?: return null
        return target.takeUnless { isFunctionWord(word) || isSemanticAnchor(word) }
    }

    fun relativeClauseResolutions(tokens: List<Token>, start: Int = 0): Set<Int> = buildSet {
        for (index in start until tokens.size) {
            relativeClauseResolutionAt(tokens, index)?.let(::add)
        }
    }

    private fun relativeClauseResolutionAt(tokens: List<Token>, index: Int): Int? {
        if (tokens.wordAt(index) !in RELATIVE_LEADS) return null
        val previous = tokens.wordAt(index - 1) ?: return null
        if (previous in COMPLEMENT_LEADS && (previous !in COMPLEMENT_NOUNS || tokens.wordAt(index - 2) in SUBJECT_PRONOUNS)) return null
        val predicate = predicateAfterSubject(tokens, index + 1) ?: return null
        return findResolution(tokens, predicate)
    }

    private fun findResolution(tokens: List<Token>, predicate: Int): Int? {
        if (tokens.wordAt(predicate) in REPORTING_VERBS) return null
        // shortcut: only unpunctuated, non-nested relative clauses; broaden with an ambiguity corpus.
        for (index in predicate + 1..predicate + MAX_RELATIVE_WORDS) {
            val word = tokens.wordAt(index) ?: return null
            if (word in RELATIVE_STOPS) return null
            val previous = tokens.wordAt(index - 1)
            if (word in FINITE_AUXILIARIES && previous != null && isLexicalPast(previous)) return index
            if (word in REPORTING_VERBS) return null
        }
        return null
    }

    private fun predicateContinuation(tokens: List<Token>, index: Int, namedSubject: Boolean): Boolean {
        val word = tokens.wordAt(index) ?: return false
        if (word in FINITE_AUXILIARIES) return true
        val next = tokens.getOrNull(index + 1) ?: return true
        val nextWord = normalizeWord(next.text)
        if (word in UNAMBIGUOUS_INTRANSITIVE_PAST) return true
        // "The note left on the table" can describe a noun rather than introduce a predicate.
        if (!namedSubject && (word.endsWith("ed") || word in PAST_PARTICIPLES) && nextWord in PARTICIPLE_MODIFIERS) return false
        if (word in INTRANSITIVE_PAST) return true
        return next.type != TokenType.WORD || nextWord in VERB_FOLLOWERS || nextWord.endsWith("ly")
    }

    private fun isFiniteVerb(word: String?): Boolean =
        word != null && (word in FINITE_AUXILIARIES || isLexicalPast(word))

    fun isLexicalPast(word: String): Boolean =
        word in INTRANSITIVE_PAST ||
            word in TRANSITIVE_PAST ||
            (word.length > MIN_PAST_LENGTH && word.endsWith("ed"))

    private fun List<Token>.wordAt(index: Int): String? =
        getOrNull(index)?.takeIf { it.type == TokenType.WORD && !it.isSubwordChunk }?.text?.let(::normalizeWord)

    private const val MAX_SUBJECT_WORDS = 4
    private const val AS_SOON_AS_WORDS = 3
    private const val MAX_INTRO_TAIL = 8
    private val INTRODUCTIONS = setOf("when", "while", "after", "before", "once", "if", "although", "because", "until")
    private val PERCEPTION_VERBS = setOf("saw", "knew", "heard", "felt", "thought", "understood")
    private const val MAX_RELATIVE_WORDS = 12
    private const val MIN_PAST_LENGTH = 4
    private val SUBJECT_PRONOUNS = setOf("i", "you", "he", "she", "it", "we", "they", "there")
    private val DETERMINERS = setOf("a", "an", "the", "my", "your", "his", "her", "our", "their", "this", "that")
    private val FINITE_AUXILIARIES =
        setOf("is", "are", "was", "were", "has", "have", "had", "can", "could", "will", "would", "must", "should")
    private val UNAMBIGUOUS_INTRANSITIVE_PAST = setOf("arrived", "came", "went", "slept", "fell", "began")
    private val INTRANSITIVE_PAST = UNAMBIGUOUS_INTRANSITIVE_PAST + setOf("left", "returned", "stopped")
    private val TRANSITIVE_PAST = setOf("read", "wrote", "made", "took", "found", "bought", "sent", "built", "chose", "got", "held", "set")
    private val PAST_PARTICIPLES = setOf("left", "read", "made", "found", "bought", "sent", "built")
    private val PARTICIPLE_MODIFIERS =
        setOf("in", "on", "at", "from", "with", "by", "to", "for", "under", "over", "near", "beside", "between", "without")
    private val RELATIVE_LEADS = setOf("that", "which", "whom")
    private val REPORTING_VERBS = setOf("said", "thought", "knew", "believed", "heard", "claimed", "reported")
    private val COMPLEMENT_NOUNS = setOf("report", "claim")
    private val COMPLEMENT_LEADS = REPORTING_VERBS + setOf("know", "think", "say", "believe", "hear", "claim", "report", "ask", "asked")
    private val INTRO_STOPS = SUBJECT_PRONOUNS + setOf("and", "or", "but", "before", "after")
    private val SUBJECT_STOPS = INTRO_STOPS + setOf("of", "in", "on", "at", "for", "with")
    private val RELATIVE_STOPS = RELATIVE_LEADS + setOf("who", "and", "or", "but", "because", "if", "when")
    private val VERB_FOLLOWERS =
        DETERMINERS + FINITE_AUXILIARIES + setOf("to", "in", "into", "on", "at", "from", "with", "before", "after", "it", "them")
}
