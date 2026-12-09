package exh.md.network

import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.mangadex_session_expired_notification_text
import tachiyomi.i18n.kmk.mangadex_session_expired_notification_title
import zoukan.desktop.compat.localized
import zoukan.desktop.tray.Notifications

/** Desktop counterpart to Android's MangaDexSessionNotifier. */
class MangaDexSessionNotifier {
    fun notifySessionExpired() {
        Notifications.post(
            localized(KMR.strings.mangadex_session_expired_notification_title),
            localized(KMR.strings.mangadex_session_expired_notification_text),
            Notifications.Kind.WARNING,
        )
    }

    fun dismiss() = Unit
}
