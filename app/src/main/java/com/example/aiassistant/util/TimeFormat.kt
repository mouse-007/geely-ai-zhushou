package com.example.aiassistant.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object TimeFormat {
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val dateFmt = DateTimeFormatter.ofPattern("MM-dd")
    private val fullFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val fileFmt = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val exportFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun relative(timestamp: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), zone)
        val today = LocalDate.now(zone)
        val date = dt.toLocalDate()
        return when {
            date == today -> dt.format(timeFmt)
            date == today.minusDays(1) -> "昨天"
            date.year == today.year -> dt.format(dateFmt)
            else -> dt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        }
    }

    fun full(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), zone).format(fullFmt)

    fun export(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), zone).format(exportFmt)

    fun fileStamp(timestamp: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), zone).format(fileFmt)
}
