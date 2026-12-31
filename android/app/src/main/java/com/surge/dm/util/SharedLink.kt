package com.surge.dm.util

import android.content.Intent
import android.text.Spanned
import android.text.style.URLSpan
import org.jsoup.Jsoup

/**
 * The link in something another app shared. Most apps put it into the text, but some send styled text (which isn't a
 * String), hide the link behind words, or put it into the subject or the clip that comes with the intent.
 */
fun sharedLink(intent: Intent): String? {
    fun <T> get(read: () -> T?): T? = runCatching(read).getOrNull() // what other apps pack in may be unreadable
    val clip = get { intent.clipData }?.let { c -> (0 until c.itemCount).map(c::getItemAt) }.orEmpty()
    val texts = listOfNotNull(get { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }) + clip.mapNotNull { it.text } +
        listOfNotNull(get { intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT) }, get { intent.getCharSequenceExtra(Intent.EXTRA_TITLE) })
    val pages = listOfNotNull(get { intent.getStringExtra(Intent.EXTRA_HTML_TEXT) }) + clip.mapNotNull { it.htmlText }
    val addresses = listOfNotNull(get { intent.dataString }) + clip.mapNotNull { it.uri?.toString() }
    return texts.firstNotNullOfOrNull { extractUrl(it.toString()) }
        ?: texts.firstNotNullOfOrNull(::behindWords)
        ?: pages.firstNotNullOfOrNull { p -> get { Jsoup.parse(p).select("a[href]").firstNotNullOfOrNull { extractUrl(it.attr("href")) } } ?: extractUrl(p) }
        ?: addresses.firstNotNullOfOrNull(::extractUrl)
        ?: texts.firstNotNullOfOrNull { bareLink(it.toString()) }
}

private fun behindWords(text: CharSequence): String? =
    (text as? Spanned)?.getSpans(0, text.length, URLSpan::class.java)?.firstNotNullOfOrNull { s -> s.url?.let(::extractUrl) }

/** "youtu.be/abc" or "www.example.com", as some apps shorten them. */
private fun bareLink(text: String): String? =
    Regex("(?<![\\w@./-])(?:www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+|(?:[a-z0-9-]+\\.)+[a-z]{2,}(?=/))$IN_LINK*", RegexOption.IGNORE_CASE)
        .find(text)?.value?.let { "https://" + withoutEnd(it) }
