package it.mensa.app.features.localgroup

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Leaderboard
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.mensa.app.features.deals.DealsRoute
import it.mensa.app.features.deals._components.DealCardView
import it.mensa.app.features.events.EventRoutes
import it.mensa.app.features.events._components.EventRowCard
import it.mensa.app.features.leaderboard.LeaderboardRoutes
import it.mensa.app.features.localoffices.LinktreeGroup
import it.mensa.app.features.localoffices.linktreeRootLinks
import it.mensa.app.features.localoffices.LocalOfficeHero
import it.mensa.app.features.localoffices.LocalOfficesRoutes
import it.mensa.app.features.localoffices.PersonGroup
import it.mensa.app.features.localoffices.PersonRowData
import it.mensa.app.features.members.MembersRoutes
import it.mensa.app.features.tableport.TableportRoutes
import it.mensa.app.features.today._components.EmptyEventHero
import it.mensa.app.features.today._components.SectionLabel
import it.mensa.app.features.today._components.SectionRow
import it.mensa.app.features.today._components.SeeAllRow
import it.mensa.app.services.audio.AudioPlayerController
import it.mensa.app.support.ExternalLinks
import it.mensa.app.support.koinAccess
import it.mensa.app.support.tr
import it.mensa.app.ui.components.MensaScaffold
import it.mensa.shared.localgroup.LocalGroupSnapshot
import it.mensa.shared.localgroup.LocalGroupState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import kotlin.math.roundToInt

/**
 * The "Gruppo locale" tab: the member's local office, made only of blocks the
 * app already has. The office page's hero, people and links
 * (LocalOfficeBlocks), Today's section labels, membership rows, next-event
 * card and see-all rows, and the deals list's cards. For the office's admins,
 * the way into the admin area. Any member can look at another office from
 * the top bar's menu, a member with none of their own (abroad) included.
 * Mirrors iOS `LocalGroupView`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocalGroupScreen(onNavigate: (String) -> Unit) {
    val repository = remember { koinAccess().localGroup }
    val state by repository.observe().collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val refresh: () -> Unit = {
        scope.launch {
            refreshing = true
            // refresh() non lancia per errori di rete, ma un'eccezione sfuggita
            // non deve far cadere l'app ne' lasciare lo spinner acceso.
            try {
                runCatching { repository.refresh() }
            } finally {
                refreshing = false
            }
        }
    }
    // Il ritorno alla propria sede va fino in fondo anche se si lascia la tab:
    // il risultato e' lo stato del repository, non di questa schermata.
    val backToMine: () -> Unit = {
        scope.launch {
            refreshing = true
            try {
                withContext(NonCancellable) { runCatching { repository.selectOffice(null) } }
            } finally {
                refreshing = false
            }
        }
    }
    // Il NavHost smonta la tab quando si cambia tab: rileggere tutto a ogni
    // ritorno sarebbe uno spreco. Si carica solo se non c'e' niente da
    // mostrare (come `needsInitialLoad` su iOS); il resto e' pull-to-refresh.
    LaunchedEffect(Unit) {
        if (needsInitialLoad(repository.observe().value)) runCatching { repository.refresh() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val shown = shownSnapshot(state)
    // L'avviso sopra la barra su ogni gruppo che non e' il proprio: con la via del
    // ritorno per chi un gruppo suo ce l'ha, una sola dichiarazione per chi e' all'estero.
    val noticeRegion = shown?.takeIf { it.isOverride }?.homeRegion
    val audioController = koinInject<AudioPlayerController>()
    val playerShown = audioController.currentTrack.collectAsStateWithLifecycle().value != null
    // Come il mini player: sopra la barra di navigazione, e sopra il player se c'e'.
    val noticeBottom = NOTICE_MARGIN + if (playerShown) MINI_PLAYER_HEIGHT + NOTICE_MARGIN else 0.dp
    var noticeHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    MensaScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                // Il gruppo sullo schermo, per intero da aperta; "Gruppo locale" (come la
                // tab) solo quando non ce n'e' uno.
                title = { Text(shown?.office?.name ?: tr("local_group.title", "Gruppo locale")) },
                actions = {
                    // Anche senza una sede propria (NoRegion/NoOffice) se ne puo' scegliere una.
                    if (state != LocalGroupState.Loading) {
                        LocalGroupMenu(snapshot = shown, onNavigate = onNavigate, onBackToMine = backToMine)
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                // La barra sta dentro il pull-to-refresh: cosi' tirando giu' in cima la
                // lista prima riapre il titolo (che ora e' il nome del gruppo), poi aggiorna.
                Box(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
                    LocalGroupBody(
                        state = state,
                        // La lista deve poter scorrere fino a liberare l'ultima riga dall'avviso.
                        bottomInset = if (noticeRegion != null) noticeHeight + noticeBottom else 0.dp,
                        onRetry = refresh,
                        onNavigate = onNavigate,
                    )
                }
            }
            OtherOfficeNotice(
                homeRegion = noticeRegion,
                onBackToMine = backToMine,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 12.dp, end = 12.dp, bottom = noticeBottom)
                    .onSizeChanged { noticeHeight = with(density) { it.height.toDp() } },
            )
        }
    }
}

/** What the tab shows under its top bar, for each [state]; [bottomInset] is kept free at the end of the list. */
@Composable
private fun LocalGroupBody(state: LocalGroupState, bottomInset: Dp, onRetry: () -> Unit, onNavigate: (String) -> Unit) {
    when (state) {
        LocalGroupState.Loading -> CenteredLoading()
        LocalGroupState.NoRegion -> CenteredMessage(
            text = tr(
                "local_group.state.no_region_pick",
                "Il registro soci non indica una regione italiana per te. Puoi comunque scegliere un gruppo locale da consultare.",
            ),
            action = pickOfficeAction(onNavigate),
        )
        LocalGroupState.NoOffice -> CenteredMessage(
            text = tr(
                "local_group.state.no_office_pick",
                "Non c'è un gruppo locale per la tua regione. Puoi comunque sceglierne uno da consultare.",
            ),
            action = pickOfficeAction(onNavigate),
        )
        is LocalGroupState.Ready -> LocalGroupContent(state.snapshot, failed = false, bottomInset, onRetry, onNavigate)
        is LocalGroupState.Failed -> state.cached?.let {
            LocalGroupContent(it, failed = true, bottomInset, onRetry, onNavigate)
        } ?: CenteredMessage(
            text = tr("local_group.state.failed", "Non siamo riusciti a caricare il gruppo locale."),
            action = tr("local_group.retry", "Riprova") to onRetry,
        )
    }
}

/** The snapshot on screen: the ready one, or the cached one under a failed refresh. */
private fun shownSnapshot(state: LocalGroupState): LocalGroupSnapshot? = when (state) {
    is LocalGroupState.Ready -> state.snapshot
    is LocalGroupState.Failed -> state.cached
    else -> null
}

/** The button under the no-office messages: the picker, the only way to see a local group then. */
@Composable
private fun pickOfficeAction(onNavigate: (String) -> Unit): Pair<String, () -> Unit> =
    tr("local_group.pick_office", "Scegli un gruppo locale") to { onNavigate(LocalGroupRoutes.OFFICES) }

/**
 * The tab's menu, for every member: another office to look at; for the
 * board, the association's figures; while another office is shown and the
 * member has one of their own, the way back to it. [snapshot] is the one on
 * screen, null when there is none (no own office, or nothing loaded).
 */
@Composable
private fun LocalGroupMenu(snapshot: LocalGroupSnapshot?, onNavigate: (String) -> Unit, onBackToMine: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val choose: (() -> Unit) -> () -> Unit = { action ->
        {
            open = false
            action()
        }
    }
    IconButton(onClick = { open = true }) {
        Icon(Icons.Outlined.MoreVert, contentDescription = tr("local_group.board.menu", "Altre azioni"))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(
            text = { Text(tr("local_group.board.switch", "Cambia gruppo locale")) },
            leadingIcon = { Icon(Icons.Outlined.Business, contentDescription = null) },
            onClick = choose { onNavigate(LocalGroupRoutes.OFFICES) },
        )
        if (snapshot?.isBoard == true) {
            DropdownMenuItem(
                text = { Text(tr("local_group.board.association", "Statistiche dell'associazione")) },
                leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null) },
                onClick = choose { onNavigate(LocalGroupRoutes.ASSOCIATION) },
            )
        }
        // Chi non ha una sede propria non ha dove tornare.
        if (snapshot != null && snapshot.isOverride && snapshot.homeRegion.isNotEmpty()) {
            DropdownMenuItem(
                text = { Text(tr("local_group.board.back_to_mine", "Torna al mio gruppo locale")) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null) },
                onClick = choose(onBackToMine),
            )
        }
    }
}

/** Nothing to show yet: never read, or failed with no snapshot to fall back on. */
private fun needsInitialLoad(state: LocalGroupState): Boolean =
    state is LocalGroupState.Loading || (state is LocalGroupState.Failed && state.cached == null)

@Composable
private fun LocalGroupContent(
    snapshot: LocalGroupSnapshot,
    failed: Boolean,
    bottomInset: Dp,
    onRetry: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    val regionMedalsEnabled = remember { koinAccess().regionMedals.isEnabled }
    // Composta come TodayScreen: ogni sezione e' un'etichetta (SectionLabel)
    // sopra il suo blocco, a 20dp dai bordi e 20dp dalla sezione prima.
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp + bottomInset)) {
        if (failed) item(key = "failed") { FailedBanner(onRetry) }
        // Il nome sta gia' nel titolo della barra: qui solo l'immagine (e la bio).
        item(key = "header") { LocalOfficeHero(office = snapshot.office, showName = false) }
        if (snapshot.admins.isNotEmpty()) item(key = "secretariat") { SecretariatSection(snapshot, onNavigate) }
        // Solo i link che l'anteprima mostra davvero: mai "Contatti" sopra un blocco vuoto.
        val links = linktreeRootLinks(snapshot.links)
        if (links.isNotEmpty()) item(key = "contacts") { ContactsSection(snapshot, links.size, onNavigate) }
        val medals = regionMedalsEnabled && snapshot.regionKey.isNotBlank()
        if (snapshot.ranking != null || medals) item(key = "ranking") { RankingSection(snapshot, medals, onNavigate) }
        snapshot.stats?.let { stats ->
            item(key = "members") {
                Section(tr("local_group.section.members", "Soci"), Icons.Outlined.Group) {
                    RowsCard {
                        SectionRow(
                            title = tr("local_group.members.active", "Iscritti in regione"),
                            icon = Icons.Outlined.Groups,
                            onClick = null,
                            value = stats.membersActive.toString(),
                        )
                        RowsDivider()
                        SectionRow(
                            title = tr("local_group.members.new_week", "Nuovi nell'ultima settimana"),
                            icon = Icons.Outlined.PersonAdd,
                            onClick = { onNavigate(LocalGroupRoutes.NEW_MEMBERS) },
                            value = stats.membersNew7d.toString(),
                        )
                    }
                }
            }
        }
        item(key = "events") { EventsSection(snapshot, onNavigate) }
        dealsSection(snapshot, onNavigate)
        adminEntry(snapshot, onNavigate)
    }
}

/** A section as Today composes them: air above, the label, then its [content]. */
@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Spacer(Modifier.height(SECTION_GAP))
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = SIDE_PADDING),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionLabel(title = title, icon = icon)
        content()
    }
}

/** The card of Today's membership rows ([SectionRow]). */
@Composable
private fun RowsCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) { content() }
}

/** The divider between two [SectionRow]s, as in MembershipSection. */
@Composable
private fun RowsDivider() {
    HorizontalDivider(modifier = Modifier.padding(start = 20.dp))
}

private val SECTION_GAP = 20.dp
private val SIDE_PADDING = 20.dp

/** A one-row notice over the page: a [RowsCard] between the side margins. */
@Composable
private fun Banner(content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = SIDE_PADDING, vertical = 8.dp)) { RowsCard(content) }
}

@Composable
private fun FailedBanner(onRetry: () -> Unit) {
    Banner {
        SectionRow(
            title = tr("local_group.state.failed", "Non siamo riusciti a caricare il gruppo locale."),
            icon = Icons.Outlined.CloudOff,
            onClick = onRetry,
        )
    }
}

/**
 * The light notice over the bottom bar while the tab shows another office
 * than the member's own (null [homeRegion]: hidden). A compact row like the
 * mini audio player's. A member with an own office reads it ([homeRegion])
 * and gets the way back ([onBackToMine]); one with none ("" [homeRegion],
 * abroad) only a plain statement, no button, so a screenshot of the page
 * can't pass them off as one of the group.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OtherOfficeNotice(homeRegion: String?, onBackToMine: () -> Unit, modifier: Modifier = Modifier) {
    // Mentre esce (dopo "Torna al tuo" lo stato non ha piu' la regione) mostra
    // l'ultima, e con lei la variante giusta.
    var lastRegion by remember { mutableStateOf(homeRegion.orEmpty()) }
    if (homeRegion != null) lastRegion = homeRegion
    val abroad = lastRegion.isEmpty()
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = homeRegion != null,
        modifier = modifier,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + fadeIn(motion.defaultEffectsSpec()),
        exit = slideOutVertically(motion.fastSpatialSpec()) { it / 2 } + fadeOut(motion.fastEffectsSpec()),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp,
            shadowElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 56.dp)
                    .padding(start = 16.dp, end = if (abroad) 16.dp else 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    Icons.Outlined.Visibility,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                // Il testo prende il posto che resta e va in ellissi: il bottone non si taglia mai.
                Column(Modifier.weight(1f)) {
                    Text(
                        if (abroad) {
                            tr("local_group.other.abroad_notice", "Sei un socio estero")
                        } else {
                            tr("local_group.other.notice", "Non è il tuo gruppo locale")
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Per chi e' all'estero la seconda riga e' il senso dell'avviso: va a capo, non in ellissi.
                    Text(
                        if (abroad) {
                            tr("local_group.other.abroad_detail", "Consulti questo gruppo locale, non ne fai parte")
                        } else {
                            tr("local_group.other.yours", "Il tuo è {region}", "region" to lastRegion)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (abroad) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!abroad) {
                    TextButton(onClick = onBackToMine) {
                        Text(tr("local_group.board.back_short", "Torna al tuo"), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/** [MiniAudioPlayer][it.mensa.app.ui.components.MiniAudioPlayer]'s height: the notice sits above it. */
private val MINI_PLAYER_HEIGHT = 56.dp

/** The air under the notice and between it and the player, as the shell leaves under the player. */
private val NOTICE_MARGIN = 8.dp

@Composable
private fun SecretariatSection(snapshot: LocalGroupSnapshot, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    val secretary = tr("local_group.role.secretary", "Segretario")
    val coSecretary = tr("local_group.role.co_secretary", "Co-segretario")
    val people = (listOfNotNull(snapshot.secretary) + snapshot.coSecretaries).map {
        PersonRowData(
            recordId = it.id,
            userId = it.user,
            name = it.name,
            image = it.image,
            role = if (it.isTheOfficer) secretary else coSecretary,
            email = it.email,
        )
    }
    Section(tr("local_group.section.secretariat", "Segreteria"), Icons.Outlined.Groups) {
        PersonGroup(
            people = people,
            onPersonClick = { onNavigate(MembersRoutes.detail(it)) },
            collection = "local_office_admins",
            horizontalPadding = 0.dp,
            onMailClick = { ExternalLinks.open(context, "mailto:$it") },
        )
    }
}

@Composable
private fun ContactsSection(snapshot: LocalGroupSnapshot, linkCount: Int, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    Section(tr("local_group.section.contacts", "Contatti"), Icons.Outlined.Link) {
        Column {
            LinktreeGroup(
                linktree = snapshot.links,
                onLinkClick = { ExternalLinks.open(context, it) },
                horizontalPadding = 0.dp,
            )
            // Come la pagina della sede: oltre i primi due, "Vedi tutti" apre il linktree.
            if (linkCount > 2) {
                SeeAllRow(
                    onClick = { onNavigate(LocalOfficesRoutes.linktree(snapshot.office.id)) },
                    label = tr("local_office.linktree.see_all", fallback = "Vedi tutti"),
                )
            }
        }
    }
}

/**
 * The office's place in the regions' ranking (only that ranking) and, with
 * [showMedals], the medals of its region: both about the office on screen,
 * never the member's own.
 */
@Composable
private fun RankingSection(snapshot: LocalGroupSnapshot, showMedals: Boolean, onNavigate: (String) -> Unit) {
    Section(tr("local_group.section.ranking", "Classifica e medaglie"), Icons.Outlined.EmojiEvents) {
        RowsCard {
            snapshot.ranking?.let { ranking ->
                SectionRow(
                    title = tr("local_group.ranking.position", "Posizione in classifica"),
                    icon = Icons.Outlined.Leaderboard,
                    onClick = { onNavigate(LeaderboardRoutes.REGIONS) },
                    value = "${ranking.position.roundToInt()}°",
                    supporting = tr("local_group.ranking.points", "{0} punti", "0" to ranking.score.roundToInt()),
                )
                if (showMedals) RowsDivider()
            }
            if (showMedals) {
                SectionRow(
                    title = tr("local_group.medals", "Medaglie della regione"),
                    icon = Icons.Outlined.WorkspacePremium,
                    onClick = { onNavigate(TableportRoutes.regionMedals(snapshot.regionKey, snapshot.office.name)) },
                )
            }
        }
    }
}

@Composable
private fun EventsSection(snapshot: LocalGroupSnapshot, onNavigate: (String) -> Unit) {
    val next = snapshot.nextEvent
    val allEvents = tr("local_group.events.all", "Tutti gli eventi")
    Section(tr("local_group.events.next", "Prossimo evento"), Icons.Outlined.CalendarMonth) {
        if (next != null) {
            // Come il prossimo evento di Today.
            EventRowCard(event = next, onClick = { onNavigate(EventRoutes.detail(next.id)) })
            SeeAllRow(onClick = { onNavigate(EventRoutes.LIST) }, label = allEvents)
        } else {
            EmptyEventHero(
                onClick = { onNavigate(EventRoutes.LIST) },
                title = tr("local_group.events.none", "Nessun evento in programma"),
                subtitle = allEvents,
            )
        }
    }
}

private fun LazyListScope.dealsSection(snapshot: LocalGroupSnapshot, onNavigate: (String) -> Unit) {
    val deals = snapshot.deals.take(MAX_DEALS)
    item(key = "deals") {
        Section(tr("local_group.section.deals", "Convenzioni"), Icons.Outlined.LocalOffer) {
            if (deals.isEmpty()) {
                Text(
                    tr("local_group.deals.none", "Nessuna convenzione attiva in regione"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // La card della lista convenzioni (DealListScreen), una sotto l'altra.
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                deals.forEach { deal ->
                    DealCardView(
                        deal = deal,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onNavigate(DealsRoute.detail(deal.id)) },
                    )
                }
            }
            SeeAllRow(onClick = { onNavigate(if (snapshot.regionKey.isBlank()) DealsRoute.LIST else DealsRoute.listInRegion(snapshot.regionKey)) }, label = tr("local_group.deals.all", "Tutte le convenzioni"))
        }
    }
}

private const val MAX_DEALS = 3

private fun LazyListScope.adminEntry(snapshot: LocalGroupSnapshot, onNavigate: (String) -> Unit) {
    if (!snapshot.isAdmin) return
    item(key = "admin") {
        // Una sola riga che si nomina da se', senza etichetta sopra (come su iOS).
        Spacer(Modifier.height(SECTION_GAP))
        Column(Modifier.padding(horizontal = SIDE_PADDING)) {
            RowsCard {
                SectionRow(
                    title = tr("local_group.admin.title", "Area segreteria"),
                    icon = Icons.Outlined.AdminPanelSettings,
                    onClick = { onNavigate(LocalGroupRoutes.ADMIN) },
                    supporting = tr("local_group.admin.subtitle", "Soci, statistiche ed eventi della sede"),
                )
            }
        }
    }
}
