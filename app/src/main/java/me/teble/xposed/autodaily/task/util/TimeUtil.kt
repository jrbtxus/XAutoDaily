package me.teble.xposed.autodaily.task.util

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
import java.time.format.DateTimeFormatter.ISO_LOCAL_TIME
import java.time.format.DateTimeFormatterBuilder
import java.util.*
import java.util.regex.Pattern

private val cnOffset = ZoneOffset.ofHours(8)
private val dateTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
private val regexTime = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}.\\d{2}:\\d{2}.*)$")

fun parseDateTime(resolver: String?): LocalDateTime? {
    if (resolver != null && regexTime.matcher(resolver).find()) {
        when {
            resolver.endsWith("Z") -> {
                return LocalDateTime.ofInstant(Instant.parse(resolver), cnOffset)
            }
            resolver[10] == 'T' -> {
                return LocalDateTime.parse(resolver, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            }
            resolver[10] == ' ' -> {
                return LocalDateTime.parse(
                    resolver, DateTimeFormatterBuilder()
                        .parseCaseInsensitive()
                        .append(ISO_LOCAL_DATE)
                        .appendLiteral(' ')
                        .append(ISO_LOCAL_TIME)
                        .toFormatter()
                )
            }
        }
    }
    return null
}

fun parseDate(resolver: String?): Date? {
    return parseDateTime(resolver)?.toDate()
}

fun LocalDateTime.format(): String =
    dateTimeFormat.format(this)

fun Date.format(): String =
    toLocalDateTime().format()

fun Date.formatDate(): String =
    toLocalDateTime().toLocalDate().toString()

fun LocalDateTime.toDate(): Date =
    Date.from(toInstant(cnOffset))

fun Date.toLocalDateTime(): LocalDateTime =
    LocalDateTime.ofInstant(toInstant(), cnOffset)

inline val LocalDateTime.timestamp: Int
    get() = this.toEpochSecond(ZoneOffset.of("+8")).toInt()

inline val LocalDateTime.millisecond: Long
    get() = this.toInstant(ZoneOffset.of("+8")).toEpochMilli()
