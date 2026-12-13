package com.kairo.reader.core.rsvp.analysis

import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.engine.AUXILIARY_BRIDGE_WORDS
import com.kairo.reader.core.rsvp.engine.ExpandedToken
import com.kairo.reader.core.rsvp.engine.FUNCTION_BRIDGE_WORDS
import com.kairo.reader.core.rsvp.engine.PRONOUN_BRIDGE_WORDS

/** The link from the preceding word. A lead can share its beat when displayed separately. */
internal enum class RsvpWordLink {
    NONE,
    START,
    LEAD,
    BIND,
}

internal fun englishWordLink(words: List<ExpandedToken>, index: Int): RsvpWordLink {
    val left = words.wholeWord(index - 1) ?: return RsvpWordLink.NONE
    val right = words.wholeWord(index) ?: return RsvpWordLink.NONE
    if (right in CONJUNCTIONS) return RsvpWordLink.START
    if (words.isBoundPair(index, left, right)) return RsvpWordLink.BIND
    if (right in ARTICLES && left !in PREPOSITIONS && left !in CONJUNCTIONS && words.wholeWord(index + 1) != null) {
        return RsvpWordLink.START
    }
    if (right in PREPOSITIONS && !isFunctionWord(left)) return RsvpWordLink.START
    if (isFunctionWord(right) || isSemanticAnchor(right) || (EnglishReadingFrequency.zipf(right) ?: 0.0) < MIN_LINK_ZIPF) {
        return RsvpWordLink.NONE
    }

    val before = words.wholeWord(index - 2)
    return when {
        before in ARTICLES && isModifier(left) && !RsvpEnglishSyntax.isLexicalPast(right) -> RsvpWordLink.BIND
        left in CONJUNCTIONS && RsvpEnglishSyntax.isLexicalPast(right) -> RsvpWordLink.BIND
        left in PRONOUN_BRIDGE_WORDS && RsvpEnglishSyntax.isLexicalPast(right) -> RsvpWordLink.LEAD
        left in FUNCTION_BRIDGE_WORDS || left in AUXILIARY_BRIDGE_WORDS -> RsvpWordLink.LEAD
        else -> RsvpWordLink.NONE
    }
}

private fun List<ExpandedToken>.isBoundPair(index: Int, left: String, right: String): Boolean = when {
    right in PARTICLES && left in PARTICLE_VERBS -> true
    left == "as" && right in AS_MODIFIERS -> wholeWord(index + 1) == "as"
    right == "as" && left in AS_MODIFIERS -> wholeWord(index - 2) == "as"
    right == "of" -> left in OF_LEADS
    else -> left == "except" && right == "for"
}

private fun List<ExpandedToken>.wholeWord(index: Int): String? {
    val token = getOrNull(index)?.token ?: return null
    return if (token.type == TokenType.WORD && !token.isSubwordChunk) normalizeWord(token.text) else null
}

private fun isModifier(word: String): Boolean =
    word in MODIFIERS || word.endsWith("ous") || word.endsWith("ful") || word.endsWith("less")

private const val MIN_LINK_ZIPF = 4.0
private val AS_MODIFIERS = setOf("soon", "long", "well", "far", "much")
private val OF_LEADS = setOf("out", "instead", "because", "front", "spite")
private val ARTICLES = setOf("a", "an", "the", "my", "your", "his", "her", "our", "their")
private val PREPOSITIONS = setOf("in", "on", "at", "to", "into", "from", "over", "under", "of", "for", "with", "by", "through")
private val CONJUNCTIONS = setOf("and", "but", "or", "nor")
private val PARTICLES = setOf("up", "out", "back", "off", "away", "down", "around", "over")
private val PARTICLE_VERBS = setOf(
    "pick", "picked", "look", "looked", "take", "took", "get", "got", "turn", "turned", "give", "gave", "put", "go", "went",
    "reach", "reached", "stand", "stood", "sit", "sat", "come", "came", "walk", "walked", "run", "ran", "bring", "brought", "set",
)
private val MODIFIERS = setOf(
    "first", "last", "next", "old", "new", "young", "little", "small", "big", "great", "long", "short", "deep", "high", "low",
    "dark", "bright", "black", "white", "red", "blue", "green", "quiet", "cold", "warm", "other", "same", "only", "own", "few",
)
