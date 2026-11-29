package it.mensa.app.support

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import it.mensa.shared.demo.DemoIdentity
import it.mensa.shared.leaderboard.LeaderboardFixtures
import it.mensa.shared.localgroup.LocalGroupFixtures
import it.mensa.shared.medals.MedalFixtures
import it.mensa.shared.medals.RegionMedalFixtures

/**
 * LaunchHarness: intent-driven launch overrides used by automation
 * (`tools/storekit`) to drive the app straight to a given screen with a
 * pre-authenticated session, so store screenshots can be captured without a
 * human tapping through login.
 *
 * It is the Android counterpart of the iOS `MENSA_LAUNCH_SCREEN` /
 * `MENSA_AUTOLOGIN_EMAIL` process-environment hooks (see
 * `iosApp/iosApp/App/iosAppApp.swift`). Android apps can't read a launcher's
 * environment, so the same knobs arrive as intent extras:
 *
 * ```
 * adb shell am start -n it.mensa.app/.MainActivity \
 *   --es mensa_screen today \
 *   --es mensa_autologin_email socio@example.org \
 *   --es mensa_autologin_pwd '••••'
 * ```
 *
 * **Only honoured on a debuggable build.** On a release APK/AAB
 * [configure] returns immediately and every field stays null, so the extras
 * are inert even if someone crafts the intent by hand.
 */
object LaunchHarness {

    const val EXTRA_SCREEN = "mensa_screen"
    const val EXTRA_EMAIL = "mensa_autologin_email"
    const val EXTRA_PASSWORD = "mensa_autologin_pwd"
    const val EXTRA_DEMO_IDENTITY = "mensa_demo_identity"
    const val EXTRA_LEADERBOARD_FIXTURE = "mensa_leaderboard_fixture"
    const val EXTRA_LEADERBOARD_ME = "mensa_leaderboard_me"
    const val EXTRA_MEDALS_FIXTURE = "mensa_medals_fixture"
    const val EXTRA_REGION_MEDALS_FIXTURE = "mensa_region_medals_fixture"
    const val EXTRA_LOCAL_GROUP_FIXTURE = "mensa_local_group_fixture"
    const val EXTRA_LOCAL_GROUP_ADMIN = "mensa_local_group_admin"
    const val EXTRA_LOCAL_GROUP_ABROAD = "mensa_local_group_abroad"

    /** Requested destination alias (e.g. `today`, `events`, `card`), or null. */
    var screen: String? = null
        private set

    private var email: String? = null
    private var password: String? = null

    /**
     * A screen to mount on its own, before and without the login: only the
     * leaderboard, medal and local group previews, which run on [LeaderboardFixtures],
     * [MedalFixtures], [RegionMedalFixtures] and [LocalGroupFixtures].
     */
    val standalonePreview: String?
        get() = screen?.takeIf { it.startsWith("leaderboard_preview") || it == "medals_preview" || it.startsWith("local_group_") || it == "changelog_preview" || it == "birthday_preview" }

    /** True when this process was launched by the screenshot/automation harness. */
    val isActive: Boolean
        get() = screen != null || email != null

    /** Credentials to sign in with before rendering, or null when not requested. */
    val autologin: Pair<String, String>?
        get() {
            val e = email ?: return null
            val p = password ?: return null
            return e to p
        }

    /**
     * Reads the harness extras off the launch [intent]. No-op unless the
     * running build is debuggable.
     */
    fun configure(context: Context, intent: Intent?) {
        if (!context.isDebuggable()) return
        val extras = intent?.extras ?: return
        extras.getString(EXTRA_SCREEN)?.takeIf { it.isNotBlank() }?.let { screen = it }
        extras.getString(EXTRA_EMAIL)?.takeIf { it.isNotBlank() }?.let { email = it }
        extras.getString(EXTRA_PASSWORD)?.takeIf { it.isNotBlank() }?.let { password = it }
        // Sostituisce nome, foto e numero tessera del socio loggato con un
        // segnaposto, cosi' gli screenshot pubblicati non espongono i dati di
        // chi ha fatto il login. Vedi [DemoIdentity].
        DemoIdentity.enabled = extras.getString(EXTRA_DEMO_IDENTITY) == "1"
        // Classifica inventata, per catturarne le schermate senza login: vedi
        // [LeaderboardFixtures] e `LeaderboardPreviewHarness`.
        LeaderboardFixtures.enabled = extras.getString(EXTRA_LEADERBOARD_FIXTURE) == "1"
        extras.getString(EXTRA_LEADERBOARD_ME)?.toIntOrNull()?.let { LeaderboardFixtures.mePlace = it }
        // Medaglie di regione inventate (e il flag acceso): vedi [RegionMedalFixtures].
        // Il medagliere ha anche la pagina personale, quindi le porta con se'.
        RegionMedalFixtures.enabled = extras.getString(EXTRA_REGION_MEDALS_FIXTURE) == "1"
        MedalFixtures.enabled = extras.getString(EXTRA_MEDALS_FIXTURE) == "1" || RegionMedalFixtures.enabled
        // Gruppo locale inventato (tab visibile anche senza flag e login), e con
        // l'area segreteria se richiesta: vedi [LocalGroupFixtures]. Va impostato
        // qui, prima che qualcuno osservi il repository.
        LocalGroupFixtures.enabled = extras.getString(EXTRA_LOCAL_GROUP_FIXTURE) == "1"
        LocalGroupFixtures.admin = extras.getString(EXTRA_LOCAL_GROUP_ADMIN) == "1"
        LocalGroupFixtures.abroad = extras.getString(EXTRA_LOCAL_GROUP_ABROAD) == "1"
        if (isActive) {
            Logger.i("LaunchHarness", "configure", "active: screen=$screen autologin=${email != null}")
        }
    }

    private fun Context.isDebuggable(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
