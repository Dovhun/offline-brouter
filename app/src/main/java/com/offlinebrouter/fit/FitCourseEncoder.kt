package com.offlinebrouter.fit

import com.garmin.fit.BufferEncoder
import com.garmin.fit.CourseMesg
import com.garmin.fit.CoursePointMesg
import com.garmin.fit.DateTime
import com.garmin.fit.Event
import com.garmin.fit.EventMesg
import com.garmin.fit.EventType
import com.garmin.fit.File as FitFileType
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.LapMesg
import com.garmin.fit.Manufacturer
import com.garmin.fit.RecordMesg
import com.garmin.fit.Sport
import com.offlinebrouter.fit.GeoJsonRouteParser.ParsedRoute
import com.offlinebrouter.fit.GeoJsonRouteParser.TurnCue
import java.text.Normalizer
import java.time.Instant
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-JVM Garmin FIT Course encoder targeting Fenix 6 Pro and Edge 530 (including ClimbPro).
 * Message order: FileId -> Course -> Lap -> Event(START) -> Record[] -> CoursePoint[] -> Event(STOP_ALL).
 */
object FitCourseEncoder {

    const val MAX_COURSE_POINTS = 200
    const val GARMIN_PRODUCT_CONNECT = 65534
    private const val SEMICIRCLES_PER_DEGREE = 2147483648.0 / 180.0
    private const val HIKING_SPEED_MPS = 4.5 / 3.6
    private const val CYCLING_SPEED_MPS = 20.0 / 3.6
    private const val MAX_UNIQUE_PREFIX_LEN = 15

    private val CYRILLIC_MAP = mapOf(
        'А' to "A", 'а' to "a", 'Б' to "B", 'б' to "b", 'В' to "V", 'в' to "v",
        'Г' to "H", 'г' to "h", 'Ґ' to "G", 'ґ' to "g", 'Д' to "D", 'д' to "d",
        'Е' to "E", 'е' to "e", 'Є' to "Ye", 'є' to "ye", 'Ж' to "Zh", 'ж' to "zh",
        'З' to "Z", 'з' to "z", 'И' to "Y", 'и' to "y", 'І' to "I", 'і' to "i",
        'Ї' to "Yi", 'ї' to "yi", 'Й' to "Y", 'й' to "y", 'К' to "K", 'к' to "k",
        'Л' to "L", 'л' to "l", 'М' to "M", 'м' to "m", 'Н' to "N", 'н' to "n",
        'О' to "O", 'о' to "o", 'П' to "P", 'п' to "p", 'Р' to "R", 'р' to "r",
        'С' to "S", 'с' to "s", 'Т' to "T", 'т' to "t", 'У' to "U", 'у' to "u",
        'Ф' to "F", 'ф' to "f", 'Х' to "Kh", 'х' to "kh", 'Ц' to "Ts", 'ц' to "ts",
        'Ч' to "Ch", 'ч' to "ch", 'Ш' to "Sh", 'ш' to "sh", 'Щ' to "Shch", 'щ' to "shch",
        'Ь' to "", 'ь' to "", 'Ю' to "Yu", 'ю' to "yu", 'Я' to "Ya", 'я' to "ya",
        'Ы' to "Y", 'ы' to "y", 'Э' to "E", 'э' to "e", 'Ё' to "Yo", 'ё' to "yo",
        'Ъ' to "", 'ъ' to "",
    )

    fun encode(
        route: ParsedRoute,
        profileName: String? = null,
        sportOverride: Sport? = null,
        courseNameOverride: String? = null,
        startEpochSeconds: Long = Instant.now().epochSecond,
    ): ByteArray {
        require(route.points.size >= 2) { "Course requires at least 2 points" }

        val sport = sportOverride ?: inferSport(profileName)
        val speedMps = if (sport == Sport.HIKING) HIKING_SPEED_MPS else CYCLING_SPEED_MPS
        val courseName = sanitizeCourseName(courseNameOverride ?: route.name, route)

        val startDt = DateTime(Instant.ofEpochSecond(startEpochSeconds))
        val startFitSec = startDt.timestamp
        val timestamps = buildMonotonicTimestamps(route.points, startFitSec, speedMps)
        val endDt = DateTime(timestamps.last())
        val elapsedSec = max(1L, timestamps.last() - startFitSec).toFloat()

        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0).apply { open() }

        // 1. FileIdMesg
        encoder.write(
            FileIdMesg().apply {
                type = FitFileType.COURSE
                manufacturer = Manufacturer.GARMIN
                product = GARMIN_PRODUCT_CONNECT
                serialNumber = deterministicSerial(courseName, startEpochSeconds)
                timeCreated = startDt
            },
        )
        // 2. CourseMesg
        encoder.write(CourseMesg().apply { name = courseName; this.sport = sport })
        // 3. LapMesg
        val first = route.points.first()
        val last = route.points.last()
        encoder.write(
            LapMesg().apply {
                messageIndex = 0
                timestamp = endDt
                startTime = startDt
                startPositionLat = degreesToSemicircles(first.lat)
                startPositionLong = degreesToSemicircles(first.lon)
                endPositionLat = degreesToSemicircles(last.lat)
                endPositionLong = degreesToSemicircles(last.lon)
                totalDistance = route.totalDistanceMeters.toFloat()
                totalAscent = route.totalAscentMeters.roundToInt().coerceIn(0, 65534)
                totalDescent = route.totalDescentMeters.roundToInt().coerceIn(0, 65534)
                totalTimerTime = elapsedSec
                totalElapsedTime = elapsedSec
                this.sport = sport
            },
        )
        // 4. EventMesg (START)
        encoder.write(
            EventMesg().apply {
                timestamp = startDt; event = Event.TIMER; eventType = EventType.START; eventGroup = 0
            },
        )
        // 5. RecordMesg[]
        for (i in route.points.indices) {
            val pt = route.points[i]
            val alt = pt.elevationMeters.toFloat()
            encoder.write(
                RecordMesg().apply {
                    timestamp = DateTime(timestamps[i])
                    positionLat = degreesToSemicircles(pt.lat)
                    positionLong = degreesToSemicircles(pt.lon)
                    altitude = alt
                    enhancedAltitude = alt
                    distance = pt.cumulativeDistanceMeters.toFloat()
                },
            )
        }
        // 6. CoursePointMesg[] (capped at 200, prioritizing sharp/high-priority turns)
        val selectedCues = selectCoursePoints(route.turnCues)
        for ((idx, cue) in selectedCues.withIndex()) {
            encoder.write(
                CoursePointMesg().apply {
                    messageIndex = idx
                    timestamp = DateTime(timestamps[cue.trackIndex])
                    positionLat = degreesToSemicircles(cue.lat)
                    positionLong = degreesToSemicircles(cue.lon)
                    distance = cue.distanceMeters.toFloat()
                    type = cue.coursePoint
                    name = transliterateToAscii(cue.label).take(MAX_UNIQUE_PREFIX_LEN).ifEmpty { "Turn" }
                },
            )
        }
        // 7. EventMesg (STOP_ALL)
        encoder.write(
            EventMesg().apply {
                timestamp = endDt; event = Event.TIMER; eventType = EventType.STOP_ALL; eventGroup = 0
            },
        )
        return encoder.close()
    }

    fun degreesToSemicircles(degrees: Double): Int =
        (degrees * SEMICIRCLES_PER_DEGREE).roundToLong()
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    fun inferSport(profileName: String?): Sport {
        val lower = profileName?.lowercase().orEmpty()
        return if (lower.contains("hik") || lower.contains("foot") || lower.contains("walk")) {
            Sport.HIKING
        } else {
            Sport.CYCLING
        }
    }

    fun transliterateToAscii(input: String): String {
        val sb = StringBuilder(input.length + 8)
        for (ch in input) sb.append(CYRILLIC_MAP[ch] ?: ch)
        val decomposed = Normalizer.normalize(sb.toString(), Normalizer.Form.NFD)
        val ascii = StringBuilder(decomposed.length)
        var lastWasSpace = false
        for (ch in decomposed) {
            when {
                ch.code in 33..126 -> { ascii.append(ch); lastWasSpace = false }
                ch.isWhitespace() && !lastWasSpace && ascii.isNotEmpty() -> {
                    ascii.append(' '); lastWasSpace = true
                }
            }
        }
        return ascii.toString().trim()
    }

    fun sanitizeCourseName(rawName: String, route: ParsedRoute? = null): String {
        val clean = transliterateToAscii(rawName).ifEmpty { "Course" }
        if (clean.length <= MAX_UNIQUE_PREFIX_LEN) return clean
        val suffix = routeFingerprint(clean, route)
        val prefix = clean.take(MAX_UNIQUE_PREFIX_LEN - suffix.length - 1).trimEnd()
        return "${prefix}_$suffix"
    }

    private fun buildMonotonicTimestamps(
        points: List<GeoJsonRouteParser.TrackPoint>,
        startFitSec: Long,
        speedMps: Double,
    ): LongArray {
        val result = LongArray(points.size)
        result[0] = startFitSec
        for (i in 1 until points.size) {
            val target = startFitSec + (points[i].cumulativeDistanceMeters / speedMps).roundToLong()
            result[i] = max(result[i - 1], target)
        }
        if (result.last() <= startFitSec) result[result.lastIndex] = startFitSec + 1L
        return result
    }

    private fun selectCoursePoints(cues: List<TurnCue>): List<TurnCue> {
        if (cues.size <= MAX_COURSE_POINTS) return cues
        return cues
            .sortedWith(compareByDescending<TurnCue> { it.priority }.thenBy { it.trackIndex })
            .take(MAX_COURSE_POINTS)
            .sortedBy { it.trackIndex }
    }

    private fun routeFingerprint(name: String, route: ParsedRoute?): String {
        var h = name.hashCode()
        if (route != null && route.points.isNotEmpty()) {
            h = 31 * h + route.points.first().lat.toBits().hashCode()
            h = 31 * h + route.points.last().lon.toBits().hashCode()
            h = 31 * h + route.totalDistanceMeters.roundToInt()
        }
        return (h and 0xFFF).toString(16).uppercase().padStart(3, '0')
    }

    private fun deterministicSerial(name: String, epochSec: Long): Long =
        (((name.hashCode().toLong() * 31L) xor epochSec) and 0x7FFFFFFFL).coerceAtLeast(1L)
}
