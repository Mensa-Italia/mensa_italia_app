package it.mensa.app.features.tableport.medals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import it.mensa.app.support.koinAccess
import it.mensa.app.support.tr
import it.mensa.app.ui.theme.DarkStage
import it.mensa.app.ui.theme.StageSurface
import it.mensa.shared.medals.RegionMedalsRepository
import it.mensa.shared.medals.RegionMedalsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One region's medals as [RegionMedalsViewModel] has them: still loading, read, or failed. */
internal sealed interface RegionMedalsLoad {
    data object Loading : RegionMedalsLoad
    data object Failed : RegionMedalsLoad
    data class Loaded(val state: RegionMedalsState) : RegionMedalsLoad
}

/** Reads the medals of [regionKey] ([RegionMedalsRepository.load]), whichever region the member is in. */
internal class RegionMedalsViewModel(
    private val regionKey: String,
    private val repository: RegionMedalsRepository = koinAccess().regionMedals,
) : ViewModel() {
    private val _state = MutableStateFlow<RegionMedalsLoad>(RegionMedalsLoad.Loading)
    val state: StateFlow<RegionMedalsLoad> = _state.asStateFlow()
    private var job: Job? = null

    init {
        load()
    }

    fun load() {
        job?.cancel()
        _state.value = RegionMedalsLoad.Loading
        job = viewModelScope.launch {
            _state.value = try {
                RegionMedalsLoad.Loaded(repository.load(regionKey))
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                RegionMedalsLoad.Failed
            }
        }
    }
}

/**
 * The medals of one region and nothing else: the page the "Gruppo locale" tab
 * opens for the office on screen, titled [regionName]. The cabinet's region
 * page ([regionPage]) without the member's own medals and without the
 * "Le mie" / "La mia regione" switch; the same filter, info sheet and showcase.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RegionMedalsScreen(regionKey: String, regionName: String, onNavigateBack: () -> Unit) = DarkStage {
    val viewModel: RegionMedalsViewModel = viewModel(key = "region_medals_$regionKey") { RegionMedalsViewModel(regionKey) }
    val load by viewModel.state.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(MedalFilter.All) }
    var openYears by remember { mutableStateOf(emptySet<Int>()) }
    var selected by remember { mutableStateOf<Medal?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(regionName.ifBlank { tr("local_group.medals", "Medaglie della regione") }) },
                subtitle = if (regionName.isNotBlank()) ({ Text(tr("local_group.medals", "Medaglie della regione")) }) else null,
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("app.back", "Indietro"))
                    }
                },
                actions = {
                    IconButton(onClick = { showInfo = true }) {
                        Icon(Icons.Outlined.Info, contentDescription = tr("leaderboard.how_it_works", "Come funziona"))
                    }
                    if (load is RegionMedalsLoad.Loaded) MedalFilterButton(filter = filter, onChange = { filter = it })
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = StageSurface,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        when (val current = load) {
            RegionMedalsLoad.Loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            RegionMedalsLoad.Failed -> Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = tr("medals.region.load_error", "Non riesco a leggere le medaglie della regione. Riprova più tardi."),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = viewModel::load) { Text(tr("local_group.retry", "Riprova")) }
            }
            is RegionMedalsLoad.Loaded -> {
                // La pagina di una regione qualsiasi: nessun "disponibile" da chiedere al socio.
                val region = regionMedalsUi(current.state, available = true, failed = false)
                val shown = remember(region.current, filter) { region.current.filter(filter::matches) }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + 32.dp,
                    ),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    regionPage(
                        region = region,
                        filter = filter,
                        shown = shown,
                        openSeasons = openYears,
                        onToggleSeason = { season -> openYears = if (season in openYears) openYears - season else openYears + season },
                        onSelect = { selected = it },
                    )
                }
            }
        }
    }

    if (showInfo) RegionMedalsInfoSheet(onDismiss = { showInfo = false })
    selected?.let { medal ->
        // Le medaglie di regione non hanno lo storico personale: il loro passato e' nelle annate.
        MedalShowcase(medal = medal, past = emptyList(), onDismiss = { selected = null })
    }
}
