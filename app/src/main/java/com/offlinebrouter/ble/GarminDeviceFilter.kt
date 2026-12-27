package com.offlinebrouter.ble

import java.util.Locale

/**
 * Pure-JVM BLE device eligibility, Garmin identification, and sort priority rules.
 */
object GarminDeviceFilter {
    const val GARMIN_MANUFACTURER_ID = 0x0087
    const val DEVICE_TYPE_UNKNOWN = 0
    const val DEVICE_TYPE_CLASSIC = 1
    const val DEVICE_TYPE_LE = 2
    const val DEVICE_TYPE_DUAL = 3

    private val GARMIN_KEYWORDS = listOf(
        "GARMIN", "FENIX", "EDGE", "FORERUNNER", "EPIX", "INSTINCT",
        "VENU", "MARQ", "VIVO", "TACTIX", "ENDURO", "APPROACH",
        "DESCENT", "QUATIX", "SWIM",
    )

    private val GARMIN_SHORT_TOKENS = Regex(
        """(?:^|[^A-Z0-9])(?:D2(?:$|[^A-Z0-9])|FR(?:[\s_-]?\d|$|[^A-Z0-9]))""",
    )

    fun isEligibleBleDevice(name: String?, deviceType: Int): Boolean {
        if (deviceType == DEVICE_TYPE_CLASSIC) return false
        val upper = name?.trim()?.uppercase(Locale.US).orEmpty()
        return !upper.startsWith("BT_")
    }

    fun isGarminName(name: String?): Boolean {
        val upper = name?.trim()?.uppercase(Locale.US).orEmpty()
        if (upper.isEmpty()) return false
        if (GARMIN_KEYWORDS.any { upper.contains(it) }) return true
        return GARMIN_SHORT_TOKENS.containsMatchIn(upper)
    }

    fun isGarminBleCandidate(
        name: String?,
        deviceType: Int,
        hasGarminManufacturerData: Boolean = false,
        serviceUuids: Collection<String> = emptyList(),
    ): Boolean {
        if (!isEligibleBleDevice(name, deviceType)) return false
        if (hasGarminManufacturerData) return true
        if (serviceUuids.any { it.equals(MultiLinkCodec.SERVICE_UUID, ignoreCase = true) }) return true
        return isGarminName(name)
    }

    fun priority(name: String?, deviceType: Int, isGarmin: Boolean): Int {
        val u = name?.uppercase(Locale.US).orEmpty()
        var score = 0
        if (u.contains("FENIX") || u.contains("BLE_EDGE") || u.contains("(BLE)EDGE")) score += 40
        if (isGarmin) score += 20
        if (deviceType == DEVICE_TYPE_LE) score += 10
        return score
    }
}
