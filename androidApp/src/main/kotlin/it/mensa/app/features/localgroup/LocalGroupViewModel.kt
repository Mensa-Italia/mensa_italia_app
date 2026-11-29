package it.mensa.app.features.localgroup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.mensa.app.support.koinAccess
import it.mensa.shared.localgroup.ExportKind
import it.mensa.shared.localgroup.LocalGroupExportFile
import it.mensa.shared.localgroup.LocalGroupPeriod
import it.mensa.shared.localgroup.LocalGroupRepository
import it.mensa.shared.localgroup.LocalGroupSnapshot
import it.mensa.shared.localgroup.LocalGroupState
import it.mensa.shared.model.EventModel
import it.mensa.shared.model.LocalOfficeModel
import it.mensa.shared.model.LocalOfficeMonthlyStatsModel
import it.mensa.shared.model.LocalOfficeStatsModel
import it.mensa.shared.model.MemberChangeModel
import it.mensa.shared.model.RegSociModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Something read on demand by an admin page: still loading, failed, or read. */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data object Failed : Loadable<Nothing>
    data class Loaded<T>(val value: T) : Loadable<T>
}

/**
 * The admin area's data ("Area segreteria"): each page makes its own
 * instance and asks only for what it shows. The office comes from the tab's
 * snapshot ([LocalGroupRepository.observe], also when a refresh failed but a
 * snapshot is cached); with none yet the tab is refreshed once.
 */
class LocalGroupViewModel(
    private val repository: LocalGroupRepository = koinAccess().localGroup,
) : ViewModel() {

    val snapshot: StateFlow<LocalGroupSnapshot?> = repository.observe()
        .map(::snapshotOf)
        .stateIn(viewModelScope, SharingStarted.Eagerly, snapshotOf(repository.observe().value))

    private val _period = MutableStateFlow(LocalGroupPeriod.DAYS_30)
    val period: StateFlow<LocalGroupPeriod> = _period.asStateFlow()

    /**
     * True when the page shows the exits to someone who sees only the last
     * [LocalGroupRules.EXITS_WINDOW_DAYS] days of them: the list and the
     * export then take 7 days, while [period] keeps the choice for "Entrati".
     */
    private val exitsLocked = MutableStateFlow(false)

    private val _changes = MutableStateFlow<Loadable<List<MemberChangeModel>>>(Loadable.Loading)
    val changes: StateFlow<Loadable<List<MemberChangeModel>>> = _changes.asStateFlow()

    private val _monthly = MutableStateFlow<Loadable<List<LocalOfficeMonthlyStatsModel>>>(Loadable.Loading)
    val monthly: StateFlow<Loadable<List<LocalOfficeMonthlyStatsModel>>> = _monthly.asStateFlow()

    private val _newMembers = MutableStateFlow<Loadable<List<RegSociModel>>>(Loadable.Loading)
    val newMembers: StateFlow<Loadable<List<RegSociModel>>> = _newMembers.asStateFlow()

    private val _events = MutableStateFlow<Loadable<List<EventModel>>>(Loadable.Loading)
    val events: StateFlow<Loadable<List<EventModel>>> = _events.asStateFlow()

    /** The office the tab shows instead of the member's own (any member can choose one), null for the own one. */
    val selectedOffice: StateFlow<String?> = repository.observeSelectedOffice()

    /**
     * Whether the member has a local office of their own, so the picker offers
     * "Il mio gruppo locale": false in [LocalGroupState.NoRegion] /
     * [LocalGroupState.NoOffice] and on another office's snapshot with no
     * [LocalGroupSnapshot.homeRegion] (a member registered abroad).
     */
    val hasOwnOffice: StateFlow<Boolean> = repository.observe()
        .map(::hasOwnOfficeIn)
        .stateIn(viewModelScope, SharingStarted.Eagerly, hasOwnOfficeIn(repository.observe().value))

    private val _offices = MutableStateFlow<Loadable<List<LocalOfficeModel>>>(Loadable.Loading)
    val offices: StateFlow<Loadable<List<LocalOfficeModel>>> = _offices.asStateFlow()

    private val _officeNames = MutableStateFlow<Loadable<Map<String, String>>>(Loadable.Loading)

    /** Every office's name by id, the member's own included: the labels of the association's table. */
    val officeNames: StateFlow<Loadable<Map<String, String>>> = _officeNames.asStateFlow()

    private val _associationStats = MutableStateFlow<Loadable<LocalOfficeStatsModel?>>(Loadable.Loading)
    val associationStats: StateFlow<Loadable<LocalOfficeStatsModel?>> = _associationStats.asStateFlow()

    private val _associationMonthly = MutableStateFlow<Loadable<List<LocalOfficeMonthlyStatsModel>>>(Loadable.Loading)
    val associationMonthly: StateFlow<Loadable<List<LocalOfficeMonthlyStatsModel>>> = _associationMonthly.asStateFlow()

    private val _officeStats = MutableStateFlow<Loadable<List<LocalOfficeStatsModel>>>(Loadable.Loading)
    val officeStats: StateFlow<Loadable<List<LocalOfficeStatsModel>>> = _officeStats.asStateFlow()

    /** The running read of each target: a new one (another period) cancels the old. */
    private val jobs = mutableMapOf<MutableStateFlow<*>, Job>()

    init {
        if (snapshot.value == null) viewModelScope.launch { repository.refresh() }
    }

    fun selectPeriod(value: LocalGroupPeriod) {
        if (value == _period.value) return
        reloadIfPeriodChanges { _period.value = value }
    }

    fun setExitsLocked(locked: Boolean) {
        if (locked == exitsLocked.value) return
        reloadIfPeriodChanges { exitsLocked.value = locked }
    }

    fun loadChanges(officeId: String) {
        val range = usedPeriod().range()
        load(_changes) { repository.loadChanges(officeId, range.from, range.to) }
    }

    fun loadMonthly(officeId: String) = load(_monthly) { repository.loadMonthly(officeId) }

    fun loadNewMembers(officeId: String) = load(_newMembers) { repository.loadNewMembers(officeId) }

    fun loadEvents(officeId: String) = load(_events) { repository.loadOfficeEvents(officeId) }

    fun loadOffices() = load(_offices) { repository.listOffices() }

    fun loadOfficeNames() = load(_officeNames) { repository.officeNames() }

    fun loadAssociationStats() = load(_associationStats) { repository.loadAssociationStats() }

    fun loadAssociationMonthly() = load(_associationMonthly) { repository.loadAssociationMonthly() }

    fun loadAllOfficeStats() = load(_officeStats) { repository.loadAllOfficeStats() }

    /**
     * Shows [officeId] in the tab (null: the member's own office, or for a
     * member with none the "no office" state again). The page
     * that asks pops right after, which clears this ViewModel: the switch and
     * its refresh run to the end anyway, their result is the tab's state.
     */
    fun selectOffice(officeId: String?) {
        viewModelScope.launch {
            withContext(NonCancellable) { runCatching { repository.selectOffice(officeId) } }
        }
    }

    /**
     * Downloads the .xlsx of [kind] and writes it in [directory] (the cache,
     * which the FileProvider shares). The movements' files take the selected
     * period; the active members' one has no dates. Throws on failure.
     */
    suspend fun export(kind: ExportKind, directory: File): File {
        val office = checkNotNull(snapshot.value).office
        val range = usedPeriod().range().takeIf { kind != ExportKind.ACTIVE }
        val bytes = repository.exportMembers(office.id, kind, range?.from, range?.to)
        val name = LocalGroupExportFile.fileName(office, kind, range?.from, range?.to)
        return withContext(Dispatchers.IO) { File(directory, name).apply { writeBytes(bytes) } }
    }

    /** The period the list and the export actually use. */
    private fun usedPeriod(): LocalGroupPeriod = if (exitsLocked.value) LocalGroupPeriod.DAYS_7 else _period.value

    private fun reloadIfPeriodChanges(change: () -> Unit) {
        val before = usedPeriod()
        change()
        if (usedPeriod() != before) snapshot.value?.let { loadChanges(it.office.id) }
    }

    private fun <T> load(target: MutableStateFlow<Loadable<T>>, read: suspend () -> T) {
        jobs.remove(target)?.cancel()
        target.value = Loadable.Loading
        jobs[target] = viewModelScope.launch {
            target.value = try {
                Loadable.Loaded(read())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Failed
            }
        }
    }

    private companion object {
        fun snapshotOf(state: LocalGroupState): LocalGroupSnapshot? = when (state) {
            is LocalGroupState.Ready -> state.snapshot
            is LocalGroupState.Failed -> state.cached
            else -> null
        }

        /**
         * [hasOwnOffice] for [state]. With nothing to tell (not read yet, or
         * failed with no snapshot) it says yes: a member who has an office must
         * not lose the way back to it, and for one who has none the row only
         * leads back to the "no office" message.
         */
        fun hasOwnOfficeIn(state: LocalGroupState): Boolean = when (state) {
            LocalGroupState.NoRegion, LocalGroupState.NoOffice -> false
            else -> snapshotOf(state)?.let { !it.isOverride || it.homeRegion.isNotEmpty() } ?: true
        }
    }
}
