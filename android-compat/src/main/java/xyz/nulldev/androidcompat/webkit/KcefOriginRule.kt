// ZOUKAN: whole file -->
package xyz.nulldev.androidcompat.webkit

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** AndroidX CustomHeader uses the allowed origin rules of WebViewCompat.addWebMessageListener. */
internal class KcefOriginRule private constructor(
    private val scheme: String,
    private val origin: HttpUrl? = null,
    private val subdomains: Boolean = false,
) {
    fun matches(url: String): Boolean {
        val requestScheme = url.substringBefore(':', "").lowercase()
        if (scheme != "*" && scheme != requestScheme) return false
        if (requestScheme != "http" && requestScheme != "https") {
            return validScheme.matches(requestScheme) && (scheme == "*" || url.startsWith("$scheme://", ignoreCase = true))
        }

        if (!url.startsWith("$requestScheme://", ignoreCase = true)) return false
        val request = url.toHttpUrlOrNull() ?: return false
        if (origin == null) return true
        if (request.port != origin.port) return false
        return if (subdomains) {
            !request.host.startsWith('.') && ".." !in request.host && request.host.endsWith(".${origin.host}")
        } else {
            request.host == origin.host
        }
    }

    companion object {
        private val validScheme = Regex("[a-z][a-z0-9+.-]*")
        private val authority =
            Regex("""(\[[0-9a-fA-F:.]+]|[\p{L}\p{N}_.-]+)(?::[0-9]+)?""")

        fun parse(rule: String): KcefOriginRule {
            if (rule == "*") return KcefOriginRule(rule)
            val scheme = rule.substringBefore("://", "").lowercase()
            require(validScheme.matches(scheme))
            val pattern = rule.substringAfter("://")
            if (scheme != "http" && scheme != "https") {
                require(pattern.isEmpty())
                return KcefOriginRule(scheme)
            }

            // Check the rule before URL normalization can discard paths, credentials or an empty port.
            val subdomains = pattern.startsWith("*.")
            val hostPort = pattern.removePrefix("*.")
            require(authority.matches(hostPort) && !hostPort.startsWith('.') && ".." !in hostPort)
            val origin = "$scheme://$hostPort".toHttpUrl()
            if (subdomains) {
                require(':' !in origin.host && !origin.host.all { it.isDigit() || it == '.' })
            }
            return KcefOriginRule(scheme, origin, subdomains)
        }
    }
}
// ZOUKAN: whole file <--
