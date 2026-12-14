package it.mensa.app.navigation

import androidx.navigation.NavController
import it.mensa.app.features.deals.DealsRoute
import it.mensa.app.features.documents.DocumentsRoutes
import it.mensa.app.features.events.EventRoutes
import it.mensa.app.features.localoffices.LocalOfficesRoutes
import it.mensa.app.features.notifications.AccountConfirmationController
import it.mensa.app.features.notifications.NotificationTarget
import it.mensa.app.features.notifications.NotificationsRoutes
import it.mensa.app.features.quid.QuidRoute
import it.mensa.app.features.receipts.ReceiptsRoutes
import it.mensa.app.features.tableport.TableportRoutes
import it.mensa.app.features.tickets.TicketsRoutes
import it.mensa.app.features.wrap.WrapActivity
import it.mensa.app.services.push.PushDeepLinkRouter
import it.mensa.shared.notifications.AppLink
import org.koin.mp.KoinPlatform
import it.mensa.app.support.koinAccess

/**
 * DeepLinkHandler — utility for routing typed notification targets to nav destinations.
 *
 * Two entry points:
 *  1. [handleNotificationTarget] — called from NotificationsListScreen / NotificationDetailScreen
 *     when the user taps a notification with a parsed [NotificationTarget].
 *  2. [handlePushTarget] — called from MensaMessagingService when an FCM push arrives
 *     and the app is foregrounded; maps [PushDeepLinkRouter.NotificationTarget] to routes.
 *
 * Mirrors iOS NotificationsListView.destinationView(for:) routing logic.
 *
 * Le rotte arrivano dagli oggetti `*Routes` delle feature e non da stringhe
 * scritte a mano: qui c'erano sia rotte duplicate a mano sia una lista di TODO
 * che aspettavano nav graph ormai cablati da tempo.
 */
object DeepLinkHandler {

    // ─── Notification target routing ──────────────────────────────────────────

    /**
     * Route a [NotificationTarget] (parsed from in-app notification model data).
     * Called from NotificationsListScreen and NotificationDetailScreen.
     */
    fun handleNotificationTarget(
        target: NotificationTarget,
        navController: NavController,
    ) {
        when (target) {
            is NotificationTarget.Event -> {
                navController.navigate(EventRoutes.detail(target.eventId))
            }
            is NotificationTarget.Deal -> {
                navController.navigate(DealsRoute.detail(target.dealId))
            }
            is NotificationTarget.SingleDocument -> {
                navController.navigate(DocumentsRoutes.detail(target.documentId))
            }
            is NotificationTarget.MultipleDocuments -> {
                navController.navigate(DocumentsRoutes.LIST)
            }
            is NotificationTarget.TicketPurchase -> {
                navController.navigate(TicketsRoutes.LIST)
            }
            is NotificationTarget.PaymentUpdateStatus -> {
                navController.navigate(ReceiptsRoutes.LIST)
            }
            is NotificationTarget.Quid -> {
                // Il nome del numero non sta nel payload: lo schermo lo mostra
                // vuoto finche' non carica i suoi dati, che e' meglio di non
                // aprirlo affatto.
                val issueId = target.categoryId.toLongOrNull()
                if (issueId != null) {
                    navController.navigate(QuidRoute.issue(issueId, ""))
                } else {
                    navController.navigate(QuidRoute.ISSUES)
                }
            }
            is NotificationTarget.QuidArticle -> {
                val articleId = target.postId.toLongOrNull()
                if (articleId != null) {
                    navController.navigate(QuidRoute.article(articleId))
                } else {
                    navController.navigate(QuidRoute.ISSUES)
                }
            }
            is NotificationTarget.QuidPdf -> {
                // Volutamente la lista e non il PDF. La rotta PDF vuole un URL,
                // il payload porta un record id, e risolverlo richiede di
                // leggere `quid.observeIssues()` cercando `id == -recordId`
                // (come fa `QuidPDFDeepLinkLoader` su iOS): e' una lettura
                // asincrona, e questa funzione naviga in modo sincrono. La
                // lista e' il posto giusto da cui l'utente arriva al PDF in un
                // tap.
                navController.navigate(QuidRoute.ISSUES)
            }
            is NotificationTarget.LocalOffice -> {
                navController.navigate(LocalOfficesRoutes.detail(target.slug))
            }
            is NotificationTarget.DeveloperMessage -> {
                // Nessuna pagina: la scheda del messaggio sale sopra a quello
                // che c'e' (vedi `LaunchNotices`), anche se gia' letto.
                runCatching { koinAccess().developerMessage.requestShow() }
            }
            is NotificationTarget.Birthday -> {
                // Come sopra: gli auguri salgono sopra a quello che c'e'.
                runCatching { koinAccess().birthdayGreeting.requestShow() }
            }
            is NotificationTarget.Wrap -> {
                // Il lettore e' un'Activity sua, a tutto schermo, sopra a quello che c'e'.
                WrapActivity.open(navController.context, target.wrapId)
            }
            is NotificationTarget.AccountConfirmation,
            is NotificationTarget.DataExportConfirmation -> {
                // No navigation — surface the modal approval sheet instead.
                runCatching {
                    AccountConfirmationController.Request.from(target)?.let {
                        KoinPlatform.getKoin().get<AccountConfirmationController>().present(it)
                    }
                }
            }
        }
    }

    /**
     * Il tocco su una notifica dall'elenco di un account sospeso. Le conferme di
     * app esterne (identita', esportazione dati) aprono il foglio, come nella
     * shell; ogni altra notifica apre solo il suo dettaglio, senza navigare verso
     * parti dell'app che il server rifiuta a un bloccato.
     */
    fun handleRestrictedNotificationTarget(
        target: NotificationTarget?,
        notificationId: String,
        navController: NavController,
    ) {
        val request = target?.let { AccountConfirmationController.Request.from(it) }
        if (request != null) {
            runCatching { KoinPlatform.getKoin().get<AccountConfirmationController>().present(request) }
        } else {
            navController.navigate(NotificationsRoutes.detail(notificationId))
        }
    }

    // ─── FCM push target routing ──────────────────────────────────────────────

    /**
     * Porta l'utente dove punta una push che ha toccato.
     *
     * Chiamata da [it.mensa.app.ui.shell.MainAppShell] quando drena
     * [it.mensa.app.services.push.PendingPushTarget]: e' li' che esiste un
     * NavController, non dentro il servizio FCM.
     *
     * [openUrl] apre gli indirizzi esterni — il guscio passa l'`UriHandler` di
     * Compose, che su Android finisce in una Chrome Custom Tab.
     */
    /**
     * Apre un link `svc.mensa.it/links/...`. Il francobollo passa dal
     * passaporto con lo stesso canale del lettore QR (`qr_stamp_id` /
     * `qr_code` sul SavedStateHandle), cosi' la conferma e' quella di sempre.
     */
    fun handleAppLink(link: AppLink, navController: NavController) {
        when (link) {
            is AppLink.Event -> navController.navigate(EventRoutes.detail(link.eventId))
            is AppLink.Stamp -> {
                navController.navigate(TableportRoutes.PASSPORT)
                navController.currentBackStackEntry?.savedStateHandle?.apply {
                    set("qr_stamp_id", link.payload.stampId)
                    set("qr_code", link.payload.verificationCode)
                }
            }
        }
    }

    fun handlePushTarget(
        target: PushDeepLinkRouter.NotificationTarget,
        navController: NavController,
        openUrl: (String) -> Unit,
    ) {
        when (target) {
            is PushDeepLinkRouter.NotificationTarget.Event -> {
                navController.navigate(EventRoutes.detail(target.eventId))
            }
            is PushDeepLinkRouter.NotificationTarget.Deal -> {
                navController.navigate(DealsRoute.detail(target.dealId))
            }
            is PushDeepLinkRouter.NotificationTarget.Document -> {
                navController.navigate(DocumentsRoutes.detail(target.documentId))
            }
            is PushDeepLinkRouter.NotificationTarget.Ticket -> {
                navController.navigate(TicketsRoutes.detail(target.ticketId))
            }
            is PushDeepLinkRouter.NotificationTarget.Quid -> {
                // `transactionId` qui e' l'id del numero, quando c'e'.
                val issueId = target.transactionId?.toLongOrNull()
                if (issueId != null) {
                    navController.navigate(QuidRoute.issue(issueId, ""))
                } else {
                    navController.navigate(QuidRoute.ISSUES)
                }
            }
            is PushDeepLinkRouter.NotificationTarget.LocalOffice -> {
                navController.navigate(LocalOfficesRoutes.detail(target.officeId))
            }
            is PushDeepLinkRouter.NotificationTarget.EventsList -> {
                navController.navigate(EventRoutes.LIST)
            }
            is PushDeepLinkRouter.NotificationTarget.ExternalUrl -> {
                openUrl(target.url)
            }
            is PushDeepLinkRouter.NotificationTarget.InApp -> {
                handleNotificationTarget(target.target, navController)
            }
            is PushDeepLinkRouter.NotificationTarget.Unknown -> {
                navController.navigate(NotificationsRoutes.LIST)
            }
        }
    }

}
