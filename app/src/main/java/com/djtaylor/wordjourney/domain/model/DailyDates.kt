package com.djtaylor.wordjourney.domain.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit

object DailyDates {
    /** Calendar days from [from] to [to] (yyyy-MM-dd); null when either date is invalid. */
    fun daysBetween(from: String, to: String): Long? =
        runCatching { ChronoUnit.DAYS.between(LocalDate.parse(from), LocalDate.parse(to)) }.getOrNull()
}
