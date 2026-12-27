package com.example.aiassistant

import com.example.aiassistant.voice.wake.WakeMediaPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeMediaPolicyTest {
    @Test
    fun tuningSwitchesForOtherAudio() {
        assertEquals(WakeMediaPolicy.NORMAL, WakeMediaPolicy.tuningFor(false))
        assertEquals(WakeMediaPolicy.MEDIA, WakeMediaPolicy.tuningFor(true))
        assertTrue(WakeMediaPolicy.MEDIA.keywordsThreshold < WakeMediaPolicy.NORMAL.keywordsThreshold)
        assertTrue(WakeMediaPolicy.MEDIA.keywordsScore >= WakeMediaPolicy.NORMAL.keywordsScore)
        assertTrue(WakeMediaPolicy.MEDIA.maxActivePaths >= WakeMediaPolicy.NORMAL.maxActivePaths)
        assertEquals(0.25f, WakeMediaPolicy.NORMAL.keywordsThreshold, 1e-6f)
        assertEquals(0.15f, WakeMediaPolicy.MEDIA.keywordsThreshold, 1e-6f)
    }

    @Test
    fun wakeWordMatcherAcceptsFullWakeWordAndCore() {
        assertTrue(WakeMediaPolicy.matchesWakeWord("你好小助手", "你好小助手"))
        assertTrue(WakeMediaPolicy.matchesWakeWord("嗯，你好小助手，今天天气怎么样", "你好小助手"))
        assertTrue(WakeMediaPolicy.matchesWakeWord("你好 小助手！", "你好小助手"))
        // 去掉「你好」后的核心词命中
        assertTrue(WakeMediaPolicy.matchesWakeWord("小助手", "你好小助手"))
        assertTrue(WakeMediaPolicy.matchesWakeWord("小助手今天天气", "你好小助手"))
        // 自定义唤醒词
        assertTrue(WakeMediaPolicy.matchesWakeWord("小智同学", "小智同学"))
        assertTrue(WakeMediaPolicy.matchesWakeWord("嗯小智同学放首歌", "小智同学"))
    }

    @Test
    fun wakeWordMatcherRejectsUnrelatedOrTooShortText() {
        assertFalse(WakeMediaPolicy.matchesWakeWord("", "你好小助手"))
        assertFalse(WakeMediaPolicy.matchesWakeWord("今天天气怎么样", "你好小助手"))
        assertFalse(WakeMediaPolicy.matchesWakeWord("这首歌真好听", "你好小助手"))
        assertFalse(WakeMediaPolicy.matchesWakeWord("小", "你好小助手"))
        assertFalse(WakeMediaPolicy.matchesWakeWord("你好小助手", ""))
        // 单字「小」不应仅凭核心词部分命中
        assertFalse(WakeMediaPolicy.matchesWakeWord("小助手", "你好小明"))
    }

    @Test
    fun confirmBufferCoversPreRollAndCooldownIsPositive() {
        assertTrue(WakeMediaPolicy.CONFIRM_MAX_FRAMES > WakeMediaPolicy.IDLE_PRE_ROLL_FRAMES)
        assertTrue(WakeMediaPolicy.CONFIRM_MAX_FRAMES * 32 >= 2_900)
        assertTrue(WakeMediaPolicy.REJECT_COOLDOWN_MS >= 1_000L)
    }
}
