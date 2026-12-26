package com.gmichelucci.phonewatchdog

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogNarratorTest {

    @Test
    fun motionThresholdFiltersNoise() {
        assertFalse(WatchdogNarrator.shouldTriggerMotion(0.4f))
        assertFalse(WatchdogNarrator.shouldTriggerMotion(1.39f))
        assertTrue(WatchdogNarrator.shouldTriggerMotion(1.4f))
        assertTrue(WatchdogNarrator.shouldTriggerMotion(5.0f))
    }

    @Test
    fun photoCooldownEnforced() {
        assertTrue(WatchdogNarrator.canTakePhoto(10_000L, 0L, 5))
        assertFalse(WatchdogNarrator.canTakePhoto(14_999L, 10_000L, 5))
        assertTrue(WatchdogNarrator.canTakePhoto(15_000L, 10_000L, 5))
    }

    @Test
    fun narrativesAndSummaryMatchExpectedFormat() {
        val t = 1_766_300_000_000L
        assertTrue(WatchdogNarrator.describeMotion(t, wokeFromIdle = true).contains("Atividade detectada"))
        assertTrue(WatchdogNarrator.describeScreenOn(t).contains("tela do celular foi acesa"))
        assertTrue(WatchdogNarrator.describeUnlocked(t).contains("desbloqueado"))
        assertTrue(WatchdogNarrator.describeAppOpened(t, "WhatsApp").contains("WhatsApp"))
        assertTrue(WatchdogNarrator.describeClick(t, "WhatsApp", "João").contains("João"))
        assertTrue(WatchdogNarrator.describeTyping(t, "Chrome", "", isPassword = true).contains("conteúdo protegido"))
        assertTrue(WatchdogNarrator.describePhoto(t, "foto_1.jpg").contains("foto_1.jpg"))

        val emptySum = WatchdogNarrator.buildSessionSummary(t, t + 60_000L, 0, 0, null, null, emptyList())
        assertTrue(emptySum.contains("Nenhuma movimentação"))

        val activeSum = WatchdogNarrator.buildSessionSummary(
            t, t + 60_000L, 3, 2, t + 1000L, t + 50_000L,
            listOf("Movimento físico", "Toque na tela"),
            listOf("WhatsApp")
        )
        assertTrue(activeSum.contains("3 evento(s)"))
        assertTrue(activeSum.contains("2 foto(s)"))
        assertTrue(activeSum.contains("WhatsApp"))
    }
}
