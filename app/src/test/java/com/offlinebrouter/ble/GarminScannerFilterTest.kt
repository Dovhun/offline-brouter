package com.offlinebrouter.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GarminScannerFilterTest {

    @Test
    fun matchesGarminByManufacturerIdEvenWithoutName() {
        assertTrue(
            GarminDeviceFilter.isGarminBleCandidate(
                name = null,
                deviceType = GarminDeviceFilter.DEVICE_TYPE_LE,
                hasGarminManufacturerData = true,
            ),
        )
        assertTrue(
            GarminDeviceFilter.isGarminBleCandidate(
                name = "Custom Watch",
                deviceType = GarminDeviceFilter.DEVICE_TYPE_DUAL,
                hasGarminManufacturerData = true,
            ),
        )
    }

    @Test
    fun matchesGarminByMultiLinkServiceUuid() {
        assertTrue(
            GarminDeviceFilter.isGarminBleCandidate(
                name = "Unnamed Device",
                deviceType = GarminDeviceFilter.DEVICE_TYPE_LE,
                serviceUuids = listOf(MultiLinkCodec.SERVICE_UUID.uppercase()),
            ),
        )
    }

    @Test
    fun matchesKnownGarminDeviceNames() {
        val garminNames = listOf(
            "fenix 6 Sapphire",
            "(BLE)Edge 530",
            "BLE_Edge 530",
            "Forerunner 965",
            "FR255",
            "FR 955",
            "D2 Mach 1",
            "epix (Gen 2)",
            "Instinct 2X Solar",
            "Venu 3",
            "MARQ Adventurer",
            "vivoactive 5",
            "tactix 7",
            "Enduro 2",
            "Approach S70",
            "Descent Mk3",
            "quatix 7",
            "Garmin Swim 2",
        )
        for (name in garminNames) {
            assertTrue(
                "Expected Garmin match for '$name'",
                GarminDeviceFilter.isGarminBleCandidate(name, GarminDeviceFilter.DEVICE_TYPE_LE),
            )
        }
    }

    @Test
    fun excludesNonGarminBluetoothDevices() {
        val nonGarmin = listOf(
            "Baseus Bowie H1s",
            "ELRS Joystick",
            "SOUNDPEATS Air5 Lite",
            "JBL Free",
            "Sony WH-1000XM5",
            "Pixel Buds Pro",
            null,
            "",
        )
        for (name in nonGarmin) {
            assertFalse(
                "Did not expect Garmin match for '$name'",
                GarminDeviceFilter.isGarminBleCandidate(name, GarminDeviceFilter.DEVICE_TYPE_LE),
            )
        }
    }

    @Test
    fun excludesBluetoothClassicDevicesIncludingBtEdge530() {
        assertFalse(
            GarminDeviceFilter.isGarminBleCandidate(
                name = "BT_Edge 530",
                deviceType = GarminDeviceFilter.DEVICE_TYPE_DUAL,
                hasGarminManufacturerData = true,
            ),
        )
        assertFalse(
            GarminDeviceFilter.isEligibleBleDevice("BT_Edge 530", GarminDeviceFilter.DEVICE_TYPE_LE),
        )
        assertFalse(
            GarminDeviceFilter.isGarminBleCandidate(
                name = "fenix 6 Sapphire",
                deviceType = GarminDeviceFilter.DEVICE_TYPE_CLASSIC,
                hasGarminManufacturerData = true,
            ),
        )
    }

    @Test
    fun prioritizesFenixAndBleEdgeAboveGenericDevices() {
        val fenixScore = GarminDeviceFilter.priority("fenix 6 Sapphire", GarminDeviceFilter.DEVICE_TYPE_LE, true)
        val edgeScore = GarminDeviceFilter.priority("(BLE)Edge 530", GarminDeviceFilter.DEVICE_TYPE_LE, true)
        val otherGarminScore = GarminDeviceFilter.priority("Venu 3", GarminDeviceFilter.DEVICE_TYPE_LE, true)
        val nonGarminScore = GarminDeviceFilter.priority("Baseus Bowie H1s", GarminDeviceFilter.DEVICE_TYPE_DUAL, false)

        assertTrue(fenixScore > otherGarminScore)
        assertTrue(edgeScore > otherGarminScore)
        assertTrue(otherGarminScore > nonGarminScore)
    }
}
