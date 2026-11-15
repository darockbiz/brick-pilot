package ro.awebdesign.brickpilot.hub.cada

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cadrele hubului CaDA, comparate cu ce a trimis aplicația oficială (jurnal HCI, 2026-11-05). */
class CadaProtocolTest {

    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun motorFramesMatchTheOfficialApp() {
        assertArrayEquals(hex("33 49 f0 80 f0 80 ff ff ff ff ff ff ff ff 21 cc"), CadaHubController.motorsFrame(0x80, 0x80))
        assertArrayEquals(hex("33 49 f0 ff f0 80 ff ff ff ff ff ff ff ff a0 cc"), CadaHubController.motorsFrame(0xFF, 0x80))
        assertArrayEquals(hex("33 49 f0 00 f0 80 ff ff ff ff ff ff ff ff a1 cc"), CadaHubController.motorsFrame(0x00, 0x80))
        assertArrayEquals(hex("33 49 f0 80 f0 aa ff ff ff ff ff ff ff ff 4b cc"), CadaHubController.motorsFrame(0x80, 0xAA))
        assertArrayEquals(hex("33 49 f0 4c f0 80 ff ff ff ff ff ff ff ff ed cc"), CadaHubController.motorsFrame(0x4C, 0x80))
    }

    @Test
    fun lightFramesMatchTheOfficialApp() {
        assertArrayEquals(hex("33 50 03 01 00 01 04 01 00 01 5b cc"), CadaHubController.lightsFrame(true))
        assertArrayEquals(hex("33 50 03 01 00 00 04 01 00 00 59 cc"), CadaHubController.lightsFrame(false))
    }

    @Test
    fun zeroSpeedStopsAndFullSpeedIsTheEnd() {
        assertEquals(0x80, CadaHubController.motorByte(0))
        assertEquals(0xFF, CadaHubController.motorByte(100))
        assertEquals(0x00, CadaHubController.motorByte(-100))
    }

    @Test
    fun smallSpeedsStartAboveTheDeadZone() {
        // Sub ~60 % motoarele nu se mișcă: viteza 1 trebuie să ajungă deja acolo
        val start = CadaHubController.MOTOR_START
        assertTrue(CadaHubController.motorByte(1) - 0x80 >= (start * 0x7F).toInt())
        assertTrue(0x80 - CadaHubController.motorByte(-1) >= (start * 0x80).toInt())
    }

    @Test
    fun speedGrowsWithTheCommand() {
        var previous = CadaHubController.motorByte(1)
        for (s in 2..100) {
            val v = CadaHubController.motorByte(s)
            assertTrue("forward $s", v >= previous)
            previous = v
        }
        previous = CadaHubController.motorByte(-1)
        for (s in 2..100) {
            val v = CadaHubController.motorByte(-s)
            assertTrue("reverse $s", v <= previous)
            previous = v
        }
    }

    @Test
    fun recognisesTheHubByName() {
        assertTrue(CadaHubController.isCadaName("CaDA PAIR 01FF"))
        assertTrue(!CadaHubController.isCadaName("Technic Hub"))
    }
}
