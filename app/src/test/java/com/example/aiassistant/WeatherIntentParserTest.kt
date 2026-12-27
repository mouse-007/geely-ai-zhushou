package com.example.aiassistant

import com.example.aiassistant.weather.WeatherIntentParser
import com.example.aiassistant.weather.WeatherPlan
import com.example.aiassistant.weather.WeatherTimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherIntentParserTest {
    private val parser = WeatherIntentParser()

    private fun plan(query: String, prev: Boolean = false): WeatherPlan? = parser.parse(query, prev)

    @Test
    fun detectsCommonWeatherQuestions() {
        assertNotNull(plan("现在天气怎么样"))
        assertNotNull(plan("今天多少度"))
        assertNotNull(plan("明天会下雨吗"))
        assertNotNull(plan("后天冷不冷"))
        assertNotNull(plan("外面热吗"))
        assertNotNull(plan("明天晴吗"))
        assertNotNull(plan("今天风大吗"))
        assertNotNull(plan("未来三天天气怎么样"))
        assertNotNull(plan("周末天气如何"))
        assertNotNull(plan("需要带伞吗"))
        assertNotNull(plan("北京温度"))
        assertNotNull(plan("现在空气质量怎么样"))
    }

    @Test
    fun rejectsNonWeatherQuestions() {
        assertNull(plan("天气之子好看吗"))
        assertNull(plan("今天吃什么"))
        assertNull(plan("帮我写个程序"))
        assertNull(plan("你好"))
        assertNull(plan(""))
        assertNull(plan("烤箱温度设多少度合适"))
        assertNull(plan("空调温度多少"))
        assertNull(plan("今天空调开多少度"))
        assertNull(plan("体温多少度算发烧"))
    }

    @Test
    fun timeRanges() {
        assertEquals(WeatherTimeRange.NOW_TODAY, plan("现在天气怎么样")?.timeRange)
        assertEquals(WeatherTimeRange.TOMORROW, plan("明天天气怎么样")?.timeRange)
        assertEquals(WeatherTimeRange.TOMORROW, plan("明晚会下雨吗")?.timeRange)
        assertEquals(WeatherTimeRange.DAY_AFTER, plan("后天会下雨吗")?.timeRange)
        assertEquals(WeatherTimeRange.NEXT_3_DAYS, plan("未来三天天气怎么样")?.timeRange)
        assertEquals(WeatherTimeRange.NEXT_3_DAYS, plan("今天和明天天气怎么样")?.timeRange)
        assertEquals(WeatherTimeRange.WEEKEND, plan("周末会下雨吗")?.timeRange)
        assertEquals(WeatherTimeRange.WEEKEND, plan("周六天气怎么样")?.timeRange)
        assertEquals(WeatherTimeRange.NOW_TODAY, plan("今天天气怎么样")?.timeRange)
    }

    @Test
    fun extractsCityNames() {
        assertEquals("北京", plan("北京今天天气怎么样")?.locationHint)
        assertEquals("上海", plan("上海明天会下雨吗")?.locationHint)
        assertEquals("北京", plan("明天北京会下雨吗")?.locationHint)
        assertEquals("杭州", plan("我在杭州，周末天气如何")?.locationHint)
        assertEquals("深圳", plan("查一下深圳的天气")?.locationHint)
        assertEquals("深圳", plan("深圳现在热不热")?.locationHint)
        assertEquals("北京", plan("去北京会下雨吗")?.locationHint)
        assertEquals("上海", plan("上海的天气")?.locationHint)
        assertEquals("北京", plan("你好，北京今天天气怎么样")?.locationHint)
        assertEquals("北京", plan("请问北京明天会下雨吗")?.locationHint)
    }

    @Test
    fun noFalseCityForGenericQuestions() {
        assertNull("今天是出门带伞的问题，不是城市", plan("今天出门要带伞吗")?.locationHint)
        assertNull(plan("外面冷吗")?.locationHint)
        assertNull(plan("今天会下雨吗")?.locationHint)
        assertNull(plan("现在多少度")?.locationHint)
        assertNull(plan("天气怎么样")?.locationHint)
        assertNull(plan("需要带伞吗")?.locationHint)
        assertNull(plan("今天需要带伞吗")?.locationHint)
        assertNull(plan("出门需要带伞吗")?.locationHint)
        assertNull(plan("外面需要带伞吗")?.locationHint)
    }

    @Test
    fun followUpRequiresPreviousWeatherTurn() {
        assertNull("没有天气上下文时「那明天呢」不算天气", plan("那明天呢", prev = false))

        val tom = plan("那明天呢", prev = true)
        assertNotNull(tom)
        assertEquals(WeatherTimeRange.TOMORROW, tom!!.timeRange)
        assertNull(tom.locationHint)
        assertTrue(tom.isFollowUp)

        val weekend = plan("周末呢", prev = true)
        assertNotNull(weekend)
        assertEquals(WeatherTimeRange.WEEKEND, weekend!!.timeRange)
        assertTrue(weekend.isFollowUp)

        val rain = plan("会下雨吗", prev = true)
        assertNotNull(rain)
        assertTrue(rain!!.isFollowUp)

        val umbrella = plan("要带伞吗", prev = true)
        assertNotNull(umbrella)
        assertTrue(umbrella!!.isFollowUp)
    }

    @Test
    fun followUpIsNotTriggeredByUnrelatedShortQuestions() {
        assertNull(plan("今天吃什么", prev = true))
        assertNull(plan("讲个笑话", prev = true))
        assertNull(plan("那呢", prev = true))
    }

    @Test
    fun explicitCityOverridesFollowUp() {
        val beijing = plan("那北京呢", prev = true)
        assertNotNull(beijing)
        assertEquals("北京", beijing!!.locationHint)
        assertFalse(beijing.isFollowUp)

        val sh = plan("上海呢", prev = true)
        assertNotNull(sh)
        assertEquals("上海", sh!!.locationHint)
        assertFalse(sh.isFollowUp)
    }

    @Test
    fun weatherWithCityIsNotFollowUp() {
        val p = plan("北京明天会下雨吗", prev = true)!!
        assertEquals("北京", p.locationHint)
        assertEquals(WeatherTimeRange.TOMORROW, p.timeRange)
        assertFalse(p.isFollowUp)
    }

    @Test
    fun parseTimeRangeDirectly() {
        assertEquals(WeatherTimeRange.NEXT_3_DAYS, parser.parseTimeRange("最近三天会下雨吗"))
        assertEquals(WeatherTimeRange.WEEKEND, parser.parseTimeRange("星期天天气"))
        assertEquals(WeatherTimeRange.DAY_AFTER, parser.parseTimeRange("后天呢"))
        assertEquals(WeatherTimeRange.NOW_TODAY, parser.parseTimeRange("冷不冷"))
    }
}
