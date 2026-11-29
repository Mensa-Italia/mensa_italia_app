package it.mensa.app.features.deals

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days

// Il DatePicker di Material lavora in mezzanotti UTC, il campo mostra la data
// locale: senza conversione una mezzanotte di Roma (23:00Z del giorno prima)
// apriva il calendario sul giorno precedente.

/** The picker's selection (UTC midnight, in millis) for the local date [instant] falls on in [zone]. */
internal fun pickerMillisOf(instant: Instant, zone: TimeZone): Long =
    instant.toLocalDateTime(zone).date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

/**
 * [current] moved to the date picked ([pickedMillis], a UTC midnight), keeping
 * its local time of day in [zone]: an existing 00:00 stays 00:00.
 */
internal fun withPickedDate(current: Instant, pickedMillis: Long, zone: TimeZone): Instant {
    val date = Instant.fromEpochMilliseconds(pickedMillis).toLocalDateTime(TimeZone.UTC).date
    return LocalDateTime(date, current.toLocalDateTime(zone).time).toInstant(zone)
}

/** True when [end] falls on a local day before [start]'s: the same day is fine. */
internal fun endsBeforeStart(start: Instant, end: Instant, zone: TimeZone): Boolean =
    end.toLocalDateTime(zone).date < start.toLocalDateTime(zone).date

/** The default end of a deal valid from [start]: a year later. */
internal fun defaultDealEnd(start: Instant): Instant = start + 365.days
