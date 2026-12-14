package it.mensa.app.ui.root

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.mensa.app.services.push.DeviceRegistrar
import it.mensa.app.support.LaunchHarness
import it.mensa.app.support.LocaleManager
import it.mensa.app.support.Logger
import it.mensa.app.support.koinAccess
import it.mensa.shared.auth.AuthState
import it.mensa.shared.auth.MembershipGate
import it.mensa.shared.net.OnlineGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform

/**
 * RootPhase — sealed hierarchy describing the current top-level phase of the app.
 *
 * State machine:
 *   Unknown   ─init()──► Loading
 *   Loading   ─auth.Authenticated + account sospeso──► AccountSuspended
 *   Loading   ─auth.Authenticated + tessera scaduta──► MembershipExpired
 *   Loading   ─auth.Authenticated + user + onboarding──► Onboarding | Main
 *   Loading   ─auth.Anonymous──► Anonymous
 *   Anonymous ─user taps Login──► (stays Anonymous, RootScreen shows Login)
 *   Anonymous ─user taps Explore──► Public
 *   Onboarding─user completes──► Main
 *   Public    ─user taps Login──► (stays Anonymous, RootScreen shows Login)
 */
sealed class RootPhase {
    data object Loading : RootPhase()
    data object Anonymous : RootPhase()
    data object Onboarding : RootPhase()
    data object Main : RootPhase()
    data object Public : RootPhase()

    /**
     * Tessera scaduta: l'unica cosa che si vede e' la pagina di rinnovo.
     * Prima questo stato non esisteva e con la tessera scaduta si entrava
     * nell'app come se niente fosse.
     */
    data object MembershipExpired : RootPhase()

    /**
     * Offline da piu' di un giorno: per continuare serve collegarsi. Vedi
     * `Connectivity` (:shared).
     */
    data object OfflineBlocked : RootPhase()

    /**
     * Account sospeso dal server (403 `account_blocked`). Vince su tutto il
     * resto: finche' dura, nessuna schermata ha niente da mostrare.
     */
    data object AccountSuspended : RootPhase()
}

class RootViewModel(
    private val localeManager: LocaleManager,
) : ViewModel() {

    private val auth = koinAccess().auth
    private val i18n = koinAccess().i18n
    private val onboarding = koinAccess().onboarding
    private val events = koinAccess().events

    private val _phase = MutableStateFlow<RootPhase>(RootPhase.Loading)
    val phase: StateFlow<RootPhase> = _phase.asStateFlow()

    /** True when we restored a session at boot (affects onboarding gate in DEBUG). */
    private var sessionRestored: Boolean = false

    /** Last locale the i18n catalog was bootstrapped for (avoids duplicate reloads). */
    private var bootstrappedLocale: String? = null

    init {
        viewModelScope.launch {
            bootstrap()
        }
        // Re-bootstrap the i18n catalog whenever the user switches language
        // (LanguagePickerScreen → LocaleManager.setLocale/clearLocale). The
        // `ready` StateFlow re-emits and every tr() call site recomposes.
        viewModelScope.launch {
            localeManager.currentLocale.collect { tag ->
                val locale = tag.ifBlank { "it" }
                if (bootstrappedLocale != null && bootstrappedLocale != locale) {
                    bootstrappedLocale = locale
                    runCatching { i18n.bootstrap(locale) }
                    Logger.i("RootVM", "i18n", "re-bootstrapped for locale: $locale")
                    // Anche le push cambiano lingua: il server la legge dalla
                    // riga di questo telefono.
                    runCatching { KoinPlatform.getKoin().get<DeviceRegistrar>().ensureRegistered() }
                }
            }
        }
    }

    private suspend fun bootstrap() {
        // 1. Bootstrap i18n (loads catalog; fallbacks work even if this fails).
        //    Honour the persisted per-app language override, else system locale.
        runCatching {
            val locale = localeManager.awaitPreferred().ifBlank { "it" }
            bootstrappedLocale = locale
            i18n.bootstrap(locale)
            Logger.i("RootVM", "i18n", "bootstrapped for locale: $locale")
        }

        // 1b. Server-driven feature switches. Awaited here so the shell never
        //     renders a section the association has switched off.
        runCatching {
            koinAccess().featureFlags.bootstrap()
            Logger.i("RootVM", "flags", "feature flags loaded")
        }

        // 2. Restore persisted auth token
        runCatching { auth.init() }

        // 2b. Automation sign-in (screenshot capture). Only ever populated on a
        //     debuggable build — see [LaunchHarness]. Runs before the phase
        //     subscription so the very first emission is already Authenticated.
        if (auth.authState.value !is AuthState.Authenticated) {
            LaunchHarness.autologin?.let { (email, password) ->
                Logger.i("RootVM", "harness", "auto-login for $email")
                runCatching { auth.login(email, password) }
                    .onFailure { Logger.w("RootVM", "harness", "auto-login failed", it) }
            }
        }

        // Record whether this was an existing session (affects onboarding gate)
        sessionRestored = auth.authState.value is AuthState.Authenticated

        // 3. Pre-warm Today DB cache — fire and forget. Nel viewModelScope e
        //    non in un `coroutineScope { launch { } }`: quello aspetta i figli,
        //    quindi l'avvio restava fermo finche' gli eventi non erano scaricati.
        if (sessionRestored) {
            viewModelScope.launch {
                runCatching { events.refresh() }
            }
        }

        // 4. Subscribe to authState + currentUser and derive phase
        combine(
            auth.authState,
            auth.currentUser,
            auth.membershipGate,
            koinAccess().connectivity.gate,
            auth.accountSuspended,
        ) { state, user, gate, online, suspended ->
            PhaseInputs(state, user, gate, online, suspended)
        }.collect { inputs ->
            _phase.value = derivePhase(inputs.state, inputs.user, inputs.gate, inputs.online, inputs.suspended)
        }
    }

    private data class PhaseInputs(
        val state: AuthState,
        val user: it.mensa.shared.model.UserModel?,
        val gate: MembershipGate,
        val online: OnlineGate,
        val suspended: Boolean,
    )

    private suspend fun derivePhase(
        state: AuthState,
        user: it.mensa.shared.model.UserModel?,
        gate: MembershipGate,
        online: OnlineGate,
        suspended: Boolean,
    ): RootPhase = when (state) {
        is AuthState.Authenticated -> {
            if (suspended) {
                // Prima di tutto: il server rifiuta qualunque richiesta, e
                // l'utente (anche col record ancora in caricamento) deve
                // sapere perche'.
                RootPhase.AccountSuspended
            } else if (user == null) {
                // User record not yet loaded — stay on Loading
                RootPhase.Loading
            } else if (LaunchHarness.isActive) {
                // Screenshot harness always wants the authenticated shell —
                // a fresh automation login would otherwise land on onboarding.
                RootPhase.Main
            } else if (online == OnlineGate.BLOCKED) {
                // Prima del muro del rinnovo: offline da piu' di un giorno la
                // tessera non si puo' verificare in nessun senso.
                RootPhase.OfflineBlocked
            } else if (online == OnlineGate.CHECKING) {
                RootPhase.Loading
            } else if (gate == MembershipGate.EXPIRED) {
                // Prima dell'onboarding: chi non e' in regola non entra, e non
                // ha senso fargli fare il giro di presentazione dell'app.
                RootPhase.MembershipExpired
            } else if (gate == MembershipGate.CHECKING) {
                // Scaduta solo secondo la cache: lo splash aspetta il server,
                // invece di aprire la Home e chiuderla subito dopo.
                RootPhase.Loading
            } else {
                val showOnboarding = onboarding.shouldShow(user)
                if (showOnboarding) RootPhase.Onboarding else RootPhase.Main
            }
        }
        is AuthState.Anonymous -> RootPhase.Anonymous
        is AuthState.Unknown -> RootPhase.Loading
    }

    /**
     * Rilegge il socio da `/api/cs/me`.
     *
     * Chiamata da [it.mensa.app.MainActivity] a ogni ON_RESUME. `auth.init()`
     * lo fa solo all'avvio a freddo, quindi un'app rimasta in background per
     * giorni — o un `/me` fallito una volta perche' offline — continuava a
     * mostrare scadenza tessera, `powers` e `addons` di allora. Non serve
     * rifare il login: il record lo scrive il server, non le credenziali.
     *
     * Se il rinnovo e' andato a buon fine, la nuova scadenza arriva di qui e
     * il gate [RootPhase.MembershipExpired] si riapre da solo, perche' la
     * fase e' derivata da `auth.currentUser`.
     */
    fun refreshUser() {
        viewModelScope.launch {
            runCatching { auth.refreshCurrentUser() }.onFailure { e ->
                Logger.w("RootVM", "refreshUser", "failed: ${e.message}")
            }
        }
    }

    /** Called when the onboarding flow completes. */
    fun onOnboardingComplete() {
        val user = auth.currentUser.value
        if (user != null) {
            runCatching { onboarding.markShown(user.id) }
        }
        _phase.value = RootPhase.Main
    }

    /**
     * Navigate to public area from anonymous landing. No-op when
     * `public_area_enabled` is off — the button is hidden in that case, this
     * guard covers deep links and any caller added later.
     */
    fun enterPublic() {
        if (!koinAccess().featureFlags.publicAreaEnabled) return
        _phase.value = RootPhase.Public
    }

    /** Return to anonymous landing from public area. */
    fun exitPublic() {
        _phase.value = RootPhase.Anonymous
    }
}
