package com.example.aiassistant

import com.example.aiassistant.voice.BargeInGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BargeInGateTest {
    private fun frame(tag: Float): FloatArray = FloatArray(512) { tag }

    private fun feed(
        gate: BargeInGate,
        count: Int,
        speech: Boolean,
        thinking: Boolean = false,
        ttsPlaying: Boolean = false,
        tag: Float = 0f,
    ): List<BargeInGate.Result> =
        (1..count).map { gate.onFrame(frame(tag + it), speech, thinking, ttsPlaying) }

    @Test
    fun thinkingTriggersAfter224msOfSpeechWithPreRoll() {
        val gate = BargeInGate()
        val preRoll = feed(gate, 10, speech = false, thinking = true, tag = 100f)
        assertTrue(preRoll.none { it.triggered })

        val burst = feed(gate, 7, speech = true, thinking = true, tag = 200f)
        assertTrue(burst.take(6).none { it.triggered })
        assertTrue(burst.take(6).all { it.candidateActive })
        val result = burst.last()
        assertTrue(result.triggered)
        // 8 帧 pre-roll（最近 8 个静音帧：103..110）+ 7 帧人声（201..207）
        assertEquals(15, result.frames.size)
        assertEquals(103f, result.frames.first()[0], 0f)
        assertEquals(110f, result.frames[7][0], 0f)
        assertEquals(207f, result.frames.last()[0], 0f)
        assertFalse(gate.isCandidateActive)
    }

    @Test
    fun speakingRequiresLongerSpeechWhenTtsActuallyPlaying() {
        val gate = BargeInGate()
        val shortBurst = feed(gate, 15, speech = true, thinking = false, ttsPlaying = true, tag = 10f)
        assertTrue("480ms 不应在播报中触发", shortBurst.none { it.triggered })
        assertTrue(shortBurst.last().candidateActive)

        val trigger = gate.onFrame(frame(99f), isSpeech = true, thinking = false, ttsPlaying = true)
        assertTrue(trigger.triggered)
        // 起点即人声，没有静音 pre-roll：候选为 16 帧语音（11..25 与触发帧 99）
        assertEquals(16, trigger.frames.size)
        assertEquals(11f, trigger.frames.first()[0], 0f)
        assertEquals(99f, trigger.frames.last()[0], 0f)
    }

    @Test
    fun speakingFallsBackToThinkingThresholdWhenTtsSilent() {
        val gate = BargeInGate()
        val results = feed(gate, 7, speech = true, thinking = false, ttsPlaying = false, tag = 1f)
        assertTrue(results.last().triggered)
        assertEquals(7, results.last().frames.size)
    }

    @Test
    fun shortNoiseAndCoughDoNotTrigger() {
        val gate = BargeInGate()
        val noise = feed(gate, 5, speech = true, thinking = true, ttsPlaying = false, tag = 5f)
        assertTrue(noise.none { it.triggered })
        val silence = feed(gate, 3, speech = false, thinking = true, ttsPlaying = false, tag = 50f)
        assertTrue(silence.none { it.triggered })
        assertFalse(gate.isCandidateActive)

        // 取消后重新计数：再来 5 帧仍不足以触发
        val again = feed(gate, 5, speech = true, thinking = true, ttsPlaying = false, tag = 70f)
        assertTrue(again.none { it.triggered })
    }

    @Test
    fun vadJitterWithinTwoFramesIsTolerated() {
        val gate = BargeInGate()
        val first = feed(gate, 4, speech = true, thinking = true, tag = 1f)
        assertTrue(first.none { it.triggered })
        // 2 帧抖动（64ms）不清空候选
        val gap = feed(gate, 2, speech = false, thinking = true, tag = 20f)
        assertTrue(gap.all { it.candidateActive && !it.triggered })
        val resume = feed(gate, 3, speech = true, thinking = true, tag = 30f)
        assertTrue("累计人声 224ms 应触发", resume.last().triggered)
        val frames = resume.last().frames
        // 4 语音 + 2 抖动 + 3 语音
        assertEquals(9, frames.size)
        assertEquals(33f, frames.last()[0], 0f)
    }

    @Test
    fun vadGapLongerThanTwoFramesCancelsCandidate() {
        val gate = BargeInGate()
        feed(gate, 4, speech = true, thinking = true, tag = 1f)
        val gap = feed(gate, 3, speech = false, thinking = true, tag = 20f)
        assertTrue(gap.none { it.triggered })
        assertFalse(gap.last().candidateActive)
        // 重新开始，再 4 帧（128ms）不足以触发，也不会把前面 128ms 累计进来
        val restart = feed(gate, 4, speech = true, thinking = true, tag = 40f)
        assertFalse(restart.last().triggered)
        assertTrue(restart.last().candidateActive)
    }

    @Test
    fun resetClearsCandidateAndHistory() {
        val gate = BargeInGate()
        feed(gate, 10, speech = false, thinking = true, tag = 10f)
        feed(gate, 5, speech = true, thinking = true, tag = 20f)
        assertTrue(gate.isCandidateActive)
        gate.reset()
        assertFalse(gate.isCandidateActive)
        val next = gate.onFrame(frame(1f), isSpeech = true, thinking = true, ttsPlaying = false)
        assertFalse(next.triggered)
        // reset 后历史为空，候选只含当前帧
        val burst = feed(gate, 6, speech = true, thinking = true, tag = 2f)
        val triggered = burst.last { it.triggered }
        assertEquals(7, triggered.frames.size)
    }
}
