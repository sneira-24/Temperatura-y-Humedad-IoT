package com.example

import com.example.model.LecturaHistorica
import com.example.model.TelemetriaUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetriaParserTest {

    @Test
    fun testTelemetriaUiStateAlertLogic() {
        val normalState = TelemetriaUiState(
            temp = 24.5,
            hum = 60.0,
            st = "normal",
            timestamp = 1000L
        )
        assertFalse(normalState.isAlert)
        assertTrue(normalState.hasReceivedData)

        val alertState = TelemetriaUiState(
            temp = 41.2,
            hum = 92.0,
            st = "alerta",
            timestamp = 2000L
        )
        assertTrue(alertState.isAlert)

        val caseInsensitiveAlert = TelemetriaUiState(
            temp = 38.0,
            hum = 80.0,
            st = " ALERTA ",
            timestamp = 3000L
        )
        assertTrue(caseInsensitiveAlert.isAlert)
    }

    @Test
    fun testBidirectionalStateAndAck() {
        val stateWithAck = TelemetriaUiState(
            actuatorState = true,
            dynamicThreshold = 35.0,
            lastAckMessage = "ACK:ACTUADOR:1",
            lastAckTimestamp = System.currentTimeMillis(),
            isAckError = false
        )
        assertTrue(stateWithAck.actuatorState)
        assertEquals(35.0, stateWithAck.dynamicThreshold, 0.01)
        assertEquals("ACK:ACTUADOR:1", stateWithAck.lastAckMessage)
        assertFalse(stateWithAck.isAckError)

        val stateWithError = TelemetriaUiState(
            lastAckMessage = "ERR:OUT_OF_RANGE",
            isAckError = true
        )
        assertTrue(stateWithError.isAckError)
    }

    @Test
    fun testLecturaHistoricaModel() {
        val lectura = LecturaHistorica(
            temp = 22.0,
            hum = 55.0,
            st = "normal",
            actuatorState = true,
            timestamp = 5000L
        )
        assertEquals(22.0, lectura.temp, 0.001)
        assertEquals(55.0, lectura.hum, 0.001)
        assertEquals("normal", lectura.st)
        assertTrue(lectura.actuatorState)
        assertFalse(lectura.isAlert)
    }
}
