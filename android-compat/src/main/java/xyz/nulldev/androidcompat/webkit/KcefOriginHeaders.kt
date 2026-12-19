// ZOUKAN: whole file -->
package xyz.nulldev.androidcompat.webkit

import org.cef.network.CefRequest
import java.util.concurrent.ConcurrentHashMap

/**
 * Each extension WebView owns its header profile. A rule installed by one extension must
 * never change what another extension, or the user's interactive browser, sends.
 * Registrations happen on the WebView thread and Chromium reads a snapshot on its IO thread.
 */
internal class KcefOriginHeaders {
    private data class Entry(val name: String, val value: String, val rules: List<KcefOriginRule>)

    @Volatile
    private var entries = emptyList<Entry>()

    @Synchronized
    fun add(name: String, value: String, origins: Set<String>) {
        require(token.matches(name) && name.lowercase() !in reserved) { "Invalid custom header name" }
        require(value.all { it == '\t' || it in ' '..'~' }) { "Invalid custom header value" }
        val rules = origins.map(KcefOriginRule::parse)
        entries = entries + Entry(name, value, rules)
    }

    @Synchronized
    fun clear(name: String, value: String) {
        entries = entries.filterNot { it.name.equals(name, ignoreCase = true) && it.value == value }
    }

    internal fun forUrl(url: String): Map<String, String> {
        val snapshot = entries
        if (snapshot.isEmpty() || !(url.startsWith("https://", true) || url.startsWith("http://", true))) return emptyMap()
        val matched = sortedMapOf<String, MutableSet<String>>(String.CASE_INSENSITIVE_ORDER)
        for (entry in snapshot) {
            if (entry.rules.any { it.matches(url) }) matched.getOrPut(entry.name) { linkedSetOf() }.add(entry.value)
        }
        return matched.mapValues { it.value.joinToString(", ") }
    }

    // A redirect can get a new resource handler, but keeps its request identifier. Remove only
    // values we supplied on the previous hop before evaluating the new destination.
    private val inFlight = ConcurrentHashMap<Long, Map<String, String>>()

    fun applyTo(request: CefRequest) {
        if (entries.isEmpty() && inFlight.isEmpty()) return
        val id = request.identifier
        val previous = inFlight.remove(id)
        if (previous != null) {
            val headers = mutableMapOf<String, String>()
            request.getHeaderMap(headers)
            val removed = headers.entries.removeIf { (name, value) ->
                previous.any { it.key.equals(name, ignoreCase = true) && it.value == value }
            }
            if (removed) request.setHeaderMap(headers)
        }
        val matched = forUrl(request.url ?: return)
        for ((name, value) in matched) request.setHeaderByName(name, value, true)
        if (id != 0L && matched.isNotEmpty()) inFlight[id] = matched
    }

    fun complete(request: CefRequest) {
        if (inFlight.isNotEmpty()) inFlight.remove(request.identifier)
    }

    @Synchronized
    fun reset() {
        entries = emptyList()
        inFlight.clear()
    }

    private companion object {
        val token = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        val reserved = setOf("host", "connection", "content-length", "transfer-encoding", "upgrade", "proxy-authorization")
    }
}
// ZOUKAN: whole file <--
