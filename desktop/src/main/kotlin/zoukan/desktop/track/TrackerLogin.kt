package zoukan.desktop.track

import android.net.Uri
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiApi
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeListApi
import eu.kanade.tachiyomi.data.track.shikimori.ShikimoriApi
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.core.common.util.lang.withNonCancellableContext
import zoukan.desktop.browser.BrowserWindow
import java.util.concurrent.atomic.AtomicReference

/**
 * Tracker sign-ins on desktop.
 *
 * MyAnimeList, AniList, Shikimori and Bangumi sign in with OAuth. Their apps are registered with
 * redirect addresses in the app's own scheme (`komikku://anilist-auth`), which a desktop has no
 * handler for, so the sign-in page opens in the built-in browser and the app catches the redirect
 * there, before the browser would try to open it. That needs no change to the trackers' app
 * registrations. The result is handled as TrackLoginActivity handles it on Android.
 *
 * Kitsu and MangaUpdates take a user name and password ([loginWithPassword]); Komga, Kavita and
 * Suwayomi are enhanced trackers that sign in through their source.
 */
class TrackerLogin(
    private val trackerManager: TrackerManager,
    private val trackPreferences: TrackPreferences,
) {

    enum class Kind { OAUTH, PASSWORD, ENHANCED }

    /** A sign-in redirect: its host and its query or fragment parameters. */
    data class Redirect(val host: String, val parameters: Map<String, String?>)

    enum class RedirectAction { SIGN_IN, SIGN_OUT, IGNORE }

    fun kindOf(tracker: Tracker): Kind = when (tracker.id) {
        trackerManager.myAnimeList.id, trackerManager.aniList.id, trackerManager.shikimori.id, trackerManager.bangumi.id,
        trackerManager.mdList.id,
        ->
            Kind.OAUTH
        trackerManager.kitsu.id, trackerManager.mangaUpdates.id -> Kind.PASSWORD
        else -> Kind.ENHANCED
    }

    /** What the password dialog calls the user name. */
    fun userNameLabel(tracker: Tracker): String = if (tracker.id == trackerManager.kitsu.id) "Email" else "User name"

    fun authUrl(tracker: Tracker): String? = when (tracker.id) {
        trackerManager.myAnimeList.id -> MyAnimeListApi.authUrl(trackPreferences, trackerManager.myAnimeList)
        trackerManager.aniList.id -> AnilistApi.authUrl()
        trackerManager.shikimori.id -> ShikimoriApi.authUrl()
        trackerManager.bangumi.id -> BangumiApi.authUrl()
        // MDList signs in to MangaDex, through the MangaDex extension
        trackerManager.mdList.id -> {
            MdUtil.getEnabledMangaDex() ?: error("Install the MangaDex extension first: MDList signs in through it")
            mangaDexAuthUrl(trackPreferences, trackerManager.mdList)
        }
        else -> null
    }?.toString()

    /** The host of the redirect address that [tracker]'s sign-in ends on, or null for a tracker without one. */
    fun redirectHost(tracker: Tracker): String? = when (tracker.id) {
        trackerManager.myAnimeList.id -> "myanimelist-auth"
        trackerManager.aniList.id -> "anilist-auth"
        trackerManager.shikimori.id -> "shikimori-auth"
        trackerManager.bangumi.id -> "bangumi-auth"
        trackerManager.mdList.id -> "mangadex-auth"
        else -> null
    }

    /**
     * Signs in to an OAuth tracker in the built-in browser. Returns true when signed in, false when
     * the user closed the window first. Throws when the browser cannot start or the tracker refuses.
     */
    suspend fun loginWithBrowser(tracker: Tracker): Boolean = withNonCancellableContext {
        // Not cancellable: the window stays open when the user leaves Settings, and a sign-in
        // finished there must still be saved. One window per tracker at a time.
        if (!inBrowser.add(tracker.id)) error("A sign-in window for ${tracker.name} is already open")
        try {
            browserLogin(tracker)
        } finally {
            inBrowser.remove(tracker.id)
        }
    }

    private val inBrowser = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    private suspend fun browserLogin(tracker: Tracker): Boolean {
        val url = authUrl(tracker) ?: error("${tracker.name} does not sign in with a browser")
        val expected = redirectHost(tracker) ?: error("${tracker.name} does not sign in with a browser")
        val redirect = AtomicReference<String?>(null)
        val opened = withContext(Dispatchers.IO) {
            val window = BrowserWindow(
                url,
                message = "Sign in to ${tracker.name}. The window closes by itself when you are done.",
                purpose = BrowserWindow.Purpose.SIGN_IN,
                interceptNavigation = { target ->
                    if (isRedirect(target)) {
                        // Stop every app-scheme redirect, but keep only this tracker's own
                        if (parseRedirect(target)?.host == expected) redirect.set(target)
                        true
                    } else {
                        false
                    }
                },
            )
            window.open().also { if (it) window.await(LOGIN_TIMEOUT_MS) { redirect.get() != null } }
        }
        if (!opened) error("The built-in browser could not start")
        val result = redirect.get() ?: return false
        return handleRedirect(result, tracker)
    }

    /**
     * Handles a redirect address, as TrackLoginActivity does: the token or code is in the query or
     * the fragment. Also used when the user pastes the address from another browser.
     */
    suspend fun handleRedirect(address: String, tracker: Tracker): Boolean {
        val redirect = requireRedirect(address)
        val expected = redirectHost(tracker) ?: error("${tracker.name} does not sign in with a browser")
        val action = decide(redirect, expected)
        if (action == RedirectAction.IGNORE) return false
        if (redirect.host == "mangadex-auth") {
            val mangaDex = MdUtil.getEnabledMangaDex() ?: error("The MangaDex extension is not installed")
            val code = redirect.parameters["code"]
            return withContext(Dispatchers.IO) {
                if (action == RedirectAction.SIGN_IN && code != null) mangaDex.login(code) else mangaDex.logout().let { false }
            } && trackerManager.mdList.isLoggedIn
        }
        val value = if (redirect.host == "anilist-auth") redirect.parameters["access_token"] else redirect.parameters["code"]
        withContext(Dispatchers.IO) {
            when {
                action == RedirectAction.SIGN_OUT || value == null -> tracker.logout()
                tracker == trackerManager.aniList -> trackerManager.aniList.login(value)
                tracker == trackerManager.bangumi -> trackerManager.bangumi.login(value)
                tracker == trackerManager.myAnimeList -> trackerManager.myAnimeList.login(value)
                else -> trackerManager.shikimori.login(value)
            }
        }
        return action == RedirectAction.SIGN_IN && tracker.isLoggedIn
    }

    suspend fun loginWithPassword(tracker: Tracker, userName: String, password: String) {
        withContext(Dispatchers.IO) { tracker.login(userName, password) }
    }

    companion object {
        /** The MangaDex sign-in address. */
        internal fun mangaDexAuthUrl(
            trackPreferences: TrackPreferences,
            mdList: eu.kanade.tachiyomi.data.track.mdlist.MdList,
        ): String = MdConstants.Login.authUrl(MdUtil.newLoginCodeVerifier(trackPreferences, mdList))

        private const val LOGIN_TIMEOUT_MS = 10 * 60 * 1000L
        private val SCHEMES = setOf("komikku", "mihon", "tachiyomisy")
        private val HOSTS = setOf("anilist-auth", "bangumi-auth", "myanimelist-auth", "shikimori-auth", "mangadex-auth")

        /** Whether [address] is a tracker sign-in address: the same parser as [parseRedirect]. */
        fun isRedirect(address: String): Boolean = parseRedirect(address) != null

        /**
         * The redirect in [address], or null when it is not a tracker sign-in address. The scheme and
         * the host are compared in lower case, once, here; the parameters keep their case.
         */
        fun parseRedirect(address: String): Redirect? {
            val trimmed = address.trim()
            if (trimmed.substringBefore("://", "").lowercase() !in SCHEMES) return null
            val host = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
            if (host !in HOSTS) return null
            val uri = Uri.parse(trimmed)
            return Redirect(host, parseParameters(uri.encodedQuery?.takeIf { it.isNotBlank() } ?: uri.encodedFragment))
        }

        /** The redirect address, or an error when it is not a tracker sign-in address. The text never holds the address. */
        fun requireRedirect(address: String): Redirect =
            parseRedirect(address) ?: error("Not a tracker sign-in address")

        /** What a sign-in for the tracker whose redirect host is [expectedHost] does with [redirect]. */
        fun decide(redirect: Redirect, expectedHost: String): RedirectAction {
            if (redirect.host != expectedHost) return RedirectAction.IGNORE
            val key = if (redirect.host == "anilist-auth") "access_token" else "code"
            return when {
                redirect.parameters[key] != null -> RedirectAction.SIGN_IN
                redirect.parameters["error"] != null -> RedirectAction.SIGN_OUT
                else -> RedirectAction.IGNORE
            }
        }

        fun parseParameters(encoded: String?): Map<String, String?> = encoded.orEmpty()
            .split("&")
            .filter { it.isNotBlank() }
            .associate {
                val parts = it.split("=", limit = 2).map(Uri::decode)
                parts[0] to parts.getOrNull(1)
            }
    }
}
