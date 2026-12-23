package com.libreproject.feature.suite.writer

import java.time.LocalDate
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ContentControlBarTest {

    private val deviceZone = TimeZone.getDefault()

    @After
    fun restoreZone() = TimeZone.setDefault(deviceZone)

    @Test
    fun pickedDate_isTheSameDayInEveryTimeZone() {
        val date = LocalDate.of(2026, 3, 5)
        for (zone in listOf("Asia/Seoul", "America/Los_Angeles", "UTC")) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            assertEquals(1_772_668_800_000L, date.toPickerMillis())
            assertEquals(date, pickerDate(1_772_668_800_000L))
        }
    }
}
