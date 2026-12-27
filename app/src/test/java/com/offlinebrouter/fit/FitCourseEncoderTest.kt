package com.offlinebrouter.fit

import com.garmin.fit.CourseMesg
import com.garmin.fit.CoursePoint
import com.garmin.fit.CoursePointMesg
import com.garmin.fit.Decode
import com.garmin.fit.Event
import com.garmin.fit.EventMesg
import com.garmin.fit.EventType
import com.garmin.fit.File as FitFileType
import com.garmin.fit.FileIdMesg
import com.garmin.fit.LapMesg
import com.garmin.fit.Manufacturer
import com.garmin.fit.Mesg
import com.garmin.fit.MesgNum
import com.garmin.fit.RecordMesg
import com.garmin.fit.Sport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.math.abs

class FitCourseEncoderTest {

    private val degPerSemicircle = 180.0 / 2147483648.0

    @Test
    fun encodesHikingCourseWithCyrillicTransliterationAndExactMessageOrder() {
        val route = GeoJsonRouteParser.parse(
            """
            {
              "type": "FeatureCollection",
              "features": [{
                "type": "Feature",
                "properties": {
                  "name": "Говерла — Петрос (Карпати)",
                  "filtered ascend": "420",
                  "voicehints": [[1, 4, 0, 500, -140], [2, 5, 0, 600, 90]]
                },
                "geometry": {
                  "type": "LineString",
                  "coordinates": [
                    [24.5000, 48.1600, 1400.0],
                    [24.5060, 48.1640, 1620.0],
                    [24.5120, 48.1680, 1820.0],
                    [24.5180, 48.1720, 1750.0]
                  ]
                }
              }]
            }
            """.trimIndent(),
        )

        val fitBytes = FitCourseEncoder.encode(
            route = route,
            profileName = "hiking-mountain",
            startEpochSeconds = 1_735_000_000L,
        )

        assertTrue("FIT SDK integrity check must pass", Decode().checkFileIntegrity(ByteArrayInputStream(fitBytes)))
        assertTrue("FitCrc16 must match trailing CRC", FitCrc16.verifyFitFileCrc(fitBytes))

        val decoded = decodeAllMessages(fitBytes)
        val order = decoded.map { it.num }
        assertEquals(MesgNum.FILE_ID, order[0])
        assertEquals(MesgNum.COURSE, order[1])
        assertEquals(MesgNum.LAP, order[2])
        assertEquals(MesgNum.EVENT, order[3])
        assertEquals(MesgNum.EVENT, order.last())

        val firstRecordIdx = order.indexOfFirst { it == MesgNum.RECORD }
        val lastRecordIdx = order.indexOfLast { it == MesgNum.RECORD }
        val firstCpIdx = order.indexOfFirst { it == MesgNum.COURSE_POINT }
        val lastCpIdx = order.indexOfLast { it == MesgNum.COURSE_POINT }
        assertEquals(4, firstRecordIdx)
        assertEquals(lastRecordIdx + 1, firstCpIdx)
        assertEquals(order.lastIndex - 1, lastCpIdx)

        val fileId = FileIdMesg(decoded[0])
        assertEquals(FitFileType.COURSE, fileId.type)
        assertEquals(Manufacturer.GARMIN, fileId.manufacturer)
        assertEquals(FitCourseEncoder.GARMIN_PRODUCT_CONNECT, fileId.product)

        val course = CourseMesg(decoded[1])
        assertEquals(Sport.HIKING, course.sport)
        assertTrue("Course name must be <= 15 ASCII chars: ${course.name}", course.name.length <= 15)
        assertTrue("Course name must be pure ASCII: ${course.name}", course.name.all { it.code in 32..126 })
        assertTrue("Ukrainian Говерла should transliterate to Hoverla", course.name.startsWith("Hoverla"))

        val lap = LapMesg(decoded[2])
        assertEquals(420, lap.totalAscent)
        assertEquals(70, lap.totalDescent)
        assertTrue(lap.totalDistance > 1500f)
        assertTrue(lap.totalTimerTime > 1000f) // ~4.5 km/h hiking pace

        val startEvent = EventMesg(decoded[3])
        val stopEvent = EventMesg(decoded.last())
        assertEquals(Event.TIMER, startEvent.event)
        assertEquals(EventType.START, startEvent.eventType)
        assertEquals(Event.TIMER, stopEvent.event)
        assertEquals(EventType.STOP_ALL, stopEvent.eventType)

        val records = decoded.filter { it.num == MesgNum.RECORD }.map { RecordMesg(it) }
        assertEquals(4, records.size)
        for (i in records.indices) {
            val latDeg = records[i].positionLat * degPerSemicircle
            val lonDeg = records[i].positionLong * degPerSemicircle
            assertTrue(abs(latDeg - route.points[i].lat) < 1e-5)
            assertTrue(abs(lonDeg - route.points[i].lon) < 1e-5)
            assertTrue(abs((records[i].enhancedAltitude ?: records[i].altitude) - route.points[i].elevationMeters) < 0.5)
            if (i > 0) {
                assertTrue("Distance must be strictly monotonic", records[i].distance > records[i - 1].distance)
                assertTrue("Timestamp must be non-decreasing", records[i].timestamp.timestamp >= records[i - 1].timestamp.timestamp)
            }
        }

        val cps = decoded.filter { it.num == MesgNum.COURSE_POINT }.map { CoursePointMesg(it) }
        assertEquals(2, cps.size)
        assertEquals(CoursePoint.SHARP_LEFT, cps[0].type)
        assertEquals(records[1].timestamp.timestamp, cps[0].timestamp.timestamp)
        assertEquals(CoursePoint.RIGHT, cps[1].type)
        assertEquals(records[2].timestamp.timestamp, cps[1].timestamp.timestamp)
    }

    @Test
    fun encodesCyclingRouteCapsCoursePointsAt200AndEnsuresUniquePrefix() {
        val points = ArrayList<GeoJsonRouteParser.TrackPoint>()
        val cues = ArrayList<GeoJsonRouteParser.TurnCue>()
        for (i in 0 until 260) {
            val lat = 49.0 + i * 0.001
            val lon = 24.0 + i * 0.001
            val dist = i * 130.0
            points.add(GeoJsonRouteParser.TrackPoint(lat, lon, 300.0 + (i % 40), dist))
            // First 200 are low-priority STRAIGHT; last 60 are high-priority U_TURN
            val (cp, label, prio) = if (i < 200) {
                Triple(CoursePoint.STRAIGHT, "Straight", 1)
            } else {
                Triple(CoursePoint.U_TURN, "U-Turn", 5)
            }
            cues.add(GeoJsonRouteParser.TurnCue(i, lat, lon, dist, cp, label, prio))
        }
        val route = GeoJsonRouteParser.ParsedRoute("Lviv Gravel Loop North", points, cues, points.last().cumulativeDistanceMeters, 400.0, 380.0)
        val fitBytes = FitCourseEncoder.encode(route, profileName = "fastbike", startEpochSeconds = 1_735_000_000L)

        assertTrue(Decode().checkFileIntegrity(ByteArrayInputStream(fitBytes)))
        val decoded = decodeAllMessages(fitBytes)
        val course = CourseMesg(decoded.first { it.num == MesgNum.COURSE })
        assertEquals(Sport.CYCLING, course.sport)

        val cps = decoded.filter { it.num == MesgNum.COURSE_POINT }.map { CoursePointMesg(it) }
        assertEquals(FitCourseEncoder.MAX_COURSE_POINTS, cps.size)
        assertEquals(60, cps.count { it.type == CoursePoint.U_TURN })
        for (i in 1 until cps.size) {
            assertTrue("CoursePoints must stay in route order", cps[i].distance >= cps[i - 1].distance)
        }

        // Two long names sharing same prefix must produce distinct <=15-char Garmin names
        val nameA = FitCourseEncoder.sanitizeCourseName("Carpathian Ridge Loop North", route)
        val nameB = FitCourseEncoder.sanitizeCourseName("Carpathian Ridge Loop South", route)
        assertTrue(nameA.length <= 15 && nameB.length <= 15)
        assertNotEquals(nameA, nameB)
    }

    private fun decodeAllMessages(bytes: ByteArray): List<Mesg> {
        val list = ArrayList<Mesg>()
        val ok = Decode().read(ByteArrayInputStream(bytes)) { mesg -> list.add(mesg) }
        assertTrue("FIT SDK Decode().read() must succeed", ok)
        return list
    }
}
