package com.kairo.reader.data.books

// Ordinary single spaces already have the desired form.
internal val REDUNDANT_WHITESPACE = Regex("""\s{2,}|[^\S ]""")
internal val REDUNDANT_HORIZONTAL_WHITESPACE = Regex("""[\t\x0B\f ]{2,}|[\t\x0B\f]""")

internal fun String.escapeBookHtml(): String =
    replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
