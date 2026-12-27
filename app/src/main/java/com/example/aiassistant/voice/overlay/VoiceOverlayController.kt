package com.example.aiassistant.voice.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.aiassistant.MainActivity
import com.example.aiassistant.voice.VoiceAssistantService
import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceUiState

/**
 * 系统顶部悬浮窗（TYPE_APPLICATION_OVERLAY）：
 * 显示在状态栏下方、屏幕顶部居中，展示当前语音状态与「你说 / 助手」交互文本；
 * 不抢焦点、外部触摸穿透；卡片可点击打开 App 语音页。所有调用都应在主线程执行。
 */
class VoiceOverlayController(context: Context) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    private var dotView: View? = null
    private var statusView: TextView? = null
    private var userLabel: TextView? = null
    private var userView: TextView? = null
    private var assistantLabel: TextView? = null
    private var assistantView: TextView? = null
    private var lastModel: VoiceOverlayModel? = null
    private var added = false

    fun render(state: VoiceUiState, enabled: Boolean, hasPermission: Boolean) {
        val model = VoiceOverlayPolicy.build(state, enabled, hasPermission)
        if (model == lastModel) return
        lastModel = model
        if (!model.visible) {
            hideView()
            return
        }
        try {
            ensureView()
            updateView(model)
        } catch (_: Exception) {
            // 权限被撤销/窗口 token 异常等：安全移除，不影响语音功能
            hideView()
        }
    }

    /** 仅重新检查可见性并刷新（权限变更后调用）。 */
    fun refresh(state: VoiceUiState, enabled: Boolean, hasPermission: Boolean) {
        lastModel = null
        render(state, enabled, hasPermission)
    }

    fun hide() {
        lastModel = null
        hideView()
    }

    private fun ensureView() {
        if (root != null) return
        val wm = windowManager ?: throw IllegalStateException("WindowManager unavailable")
        val ctx = appContext

        val rootFrame = FrameLayout(ctx).apply {
            setPadding(dp(12), 0, dp(12), 0)
            clipToPadding = false
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(CARD_BG)
                setStroke(dp(1), CARD_STROKE)
            }
            isClickable = true
            isFocusable = false
            elevation = dp(8).toFloat()
            setOnClickListener { openApp() }
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(ctx)
        header.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        val status = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val labelColor = 0x99FFFFFF.toInt()
        val bodyColor = Color.WHITE

        val uLabel = TextView(ctx).apply {
            text = "你说"
            setTextColor(labelColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        val uText = TextView(ctx).apply {
            setTextColor(0xFFE3ECFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(uLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        card.addView(uText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val aLabel = TextView(ctx).apply {
            text = "助手"
            setTextColor(labelColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        val aText = TextView(ctx).apply {
            setTextColor(bodyColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.05f)
        }
        card.addView(aLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        card.addView(aText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        rootFrame.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        val screenWidth = appContext.resources.displayMetrics.widthPixels
        val width = minOf(screenWidth, dp(560 + 24))
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                @Suppress("DEPRECATION") WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = statusBarHeight() + dp(8)
        }
        wm.addView(rootFrame, lp)
        root = rootFrame
        dotView = dot
        statusView = status
        userLabel = uLabel
        userView = uText
        assistantLabel = aLabel
        assistantView = aText
        added = true
    }

    private fun updateView(model: VoiceOverlayModel) {
        if (!added) return
        (dotView?.background as? GradientDrawable ?: GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }).also { d ->
            d.shape = GradientDrawable.OVAL
            d.setColor(phaseColor(model.phase))
            dotView?.background = d
        }
        statusView?.text = model.statusText

        val user = model.userText
        val hasUser = !user.isNullOrBlank()
        userLabel?.visibility = if (hasUser) View.VISIBLE else View.GONE
        userView?.visibility = if (hasUser) View.VISIBLE else View.GONE
        userView?.text = user.orEmpty()

        val assistant = model.assistantText
        val hasAssistant = !assistant.isNullOrBlank()
        assistantLabel?.visibility = if (hasAssistant) View.VISIBLE else View.GONE
        assistantView?.visibility = if (hasAssistant) View.VISIBLE else View.GONE
        assistantView?.text = assistant.orEmpty()
    }

    private fun hideView() {
        val view = root
        root = null
        dotView = null
        statusView = null
        userLabel = null
        userView = null
        assistantLabel = null
        assistantView = null
        added = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun openApp() {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(VoiceAssistantService.EXTRA_OPEN_VOICE, true)
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun statusBarHeight(): Int {
        val res = appContext.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(dp(32)) else dp(32)
    }

    private fun dp(value: Int): Int {
        val density = appContext.resources.displayMetrics.density
        return (value * density + 0.5f).toInt()
    }

    private fun phaseColor(phase: VoicePhase): Int = when (phase) {
        VoicePhase.LISTENING -> 0xFF2EAD8F.toInt()
        VoicePhase.RECOGNIZING -> 0xFF0E7490.toInt()
        VoicePhase.THINKING -> 0xFFC47A2C.toInt()
        VoicePhase.SPEAKING -> 0xFF4F6BFF.toInt()
        VoicePhase.PAUSED -> 0xFFB58A2A.toInt()
        VoicePhase.ERROR -> 0xFFE05252.toInt()
        else -> 0xFF5B7CFA.toInt()
    }

    private companion object {
        const val CARD_BG = 0xE61B1B1F.toInt()
        const val CARD_STROKE = 0x33FFFFFF
    }
}
