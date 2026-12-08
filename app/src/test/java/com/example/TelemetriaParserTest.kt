package com.example

import com.example.data.local.TelemetriaRepository
import com.example.model.LecturaHistorica
import com.example.model.TelemetriaUiState
import com.example.mqtt.TelemetryProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetriaParserTest {

    @Test
    fun testTelemetriaUiStateAlertLogic() {
        val normalState = TelemetriaUiState(
            temp = 24.5,
            turb = 60.0,
            st = "normal",
            timestamp = 1000L
        )
        assertFalse(normalState.isAlert)
        assertTrue(normalState.hasReceivedData)

        val alertState = TelemetriaUiState(
            temp = 41.2,
            turb = 92.0,
            st = "alerta",
            timestamp = 2000L
        )
        assertTrue(alertState.isAlert)

        val caseInsensitiveAlert = TelemetriaUiState(
            temp = 38.0,
            turb = 80.0,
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
            turb = 55.0,
            st = "normal",
            actuatorState = true,
            timestamp = 5000L,
            isCachedFromEsp = true
        )
        assertEquals(22.0, lectura.temp, 0.001)
        assertEquals(55.0, lectura.turb, 0.001)
        assertEquals("normal", lectura.st)
        assertTrue(lectura.actuatorState)
        assertTrue(lectura.isCachedFromEsp)
        assertFalse(lectura.isAlert)
    }

    @Test
    fun testJsonIntegrityValidationRejectsCorruptOrIncompleteFrames() {
        // Trama válida completa
        val valid = TelemetryProtocol.parseValidTelemetry(
            """{"temp":25.4,"turb":61.0,"st":"normal","act":1,"u_temp":40.0,"u_turb":50.0,"boot":"A1B2C3D4","seq":7,"cached":true}""",
            nowMillis = 12345L
        )
        assertNotNull(valid)
        assertEquals(25.4, valid!!.temp, 0.001)
        assertEquals(61.0, valid.turb, 0.001)
        assertEquals("normal", valid.st)
        assertEquals(true, valid.actuatorState)
        assertEquals("A1B2C3D4", valid.bootId)
        assertEquals(7L, valid.espSeq)
        assertTrue(valid.isCachedFromEsp)

        // Tramas cortadas / corruptas / campos faltantes / fuera de rango físico -> descartadas
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":24.5,"turb":60"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""texto plano invalido"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":24.5,"st":"normal"}"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":"no_num","turb":60,"st":"normal"}"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":999.0,"turb":60,"st":"normal"}"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":25.0,"turb":5000.0,"st":"normal"}"""))
        assertNull(TelemetryProtocol.parseValidTelemetry("""{"temp":25.0,"turb":60.0,"st":""}"""))
    }

    @Test
    fun testExponentialBackoffWithCap() {
        assertEquals(2, TelemetryProtocol.computeBackoffSeconds(1))
        assertEquals(4, TelemetryProtocol.computeBackoffSeconds(2))
        assertEquals(8, TelemetryProtocol.computeBackoffSeconds(3))
        assertEquals(16, TelemetryProtocol.computeBackoffSeconds(4))
        assertEquals(32, TelemetryProtocol.computeBackoffSeconds(5))
        assertEquals(60, TelemetryProtocol.computeBackoffSeconds(6))
        assertEquals(60, TelemetryProtocol.computeBackoffSeconds(10))
    }

    @Test
    fun testRoomDedupKey() {
        val key1 = TelemetriaRepository.buildDedupKey("BOOT1", 42L, 1000L, 25.0, 60.0, "normal")
        val key2 = TelemetriaRepository.buildDedupKey("BOOT1", 42L, 9999L, 25.0, 60.0, "normal")
        assertEquals(key1, key2)
    }

    @Test
    fun testPendingAckTimeoutResolution() {
        val manager = com.example.mqtt.MqttManager()
        val pendingLabel = "Enviando prueba comando inexistente..."

        // Caso 1: Sigue en 'Enviando...' -> timeout debe marcar error explícito
        manager.updatePendingAckStatus(pendingLabel, isError = false)
        val timedOut = manager.resolvePendingAckTimeout(
            expectedPendingMessage = pendingLabel,
            timeoutMessage = "ERR:SIN_RESPUESTA_ESP32"
        )
        assertTrue(timedOut)
        assertEquals("ERR:SIN_RESPUESTA_ESP32", manager.telemetriaState.value.lastAckMessage)
        assertTrue(manager.telemetriaState.value.isAckError)

        // Caso 2: Llegó respuesta real antes del timeout -> no debe sobrescribirse
        manager.updatePendingAckStatus(pendingLabel, isError = false)
        manager.updatePendingAckStatus("ERR:UNKNOWN_COMMAND", isError = true)
        val overwritten = manager.resolvePendingAckTimeout(
            expectedPendingMessage = pendingLabel,
            timeoutMessage = "ERR:SIN_RESPUESTA_ESP32"
        )
        assertFalse(overwritten)
        assertEquals("ERR:UNKNOWN_COMMAND", manager.telemetriaState.value.lastAckMessage)
    }
}
