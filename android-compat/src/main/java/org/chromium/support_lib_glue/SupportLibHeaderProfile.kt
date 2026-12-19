// ZOUKAN: whole file -->
package org.chromium.support_lib_glue

import android.webkit.WebView
import xyz.nulldev.androidcompat.webkit.KcefWebViewProvider
import java.lang.reflect.InvocationHandler

/** The extension provides its own boundary interfaces. Do not shadow them on the host classpath. */
internal object SupportLibHeaderProfile {
    @JvmStatic
    fun forWebView(view: WebView): InvocationHandler {
        val headers = (view.webViewProvider as KcefWebViewProvider).originHeaders
        val profile = boundary { name, args ->
            when (name) {
                "addOriginMatchedHeader" -> {
                    val origins = (args[2] as Set<*>).mapTo(linkedSetOf()) { it as String }
                    headers.add(args[0] as String, args[1] as String, origins)
                }
                "clearOriginMatchedHeader" -> headers.clear(args[0] as String, args[1] as String)
                else -> throw UnsupportedOperationException(name)
            }
            null
        }
        return boundary { name, args ->
            if (name != "getProfile" || args.isNotEmpty()) throw UnsupportedOperationException(name)
            profile
        }
    }

    private fun boundary(call: (String, Array<out Any?>) -> Any?) = InvocationHandler { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args[0]
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "Zoukan WebView boundary"
            else -> call(method.name, args.orEmpty())
        }
    }
}
// ZOUKAN: whole file <--
