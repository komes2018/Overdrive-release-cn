package com.overdrive.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.overdrive.app.services.KeepAliveAccessibilityService
import java.util.Locale

/**
 * App-process floating HUD overlay shown while steering-wheel Climate Blind-Control
 * Mode is active. Non-focusable and non-touchable so it never steals focus from
 * navigation/media or intercepts screen touches.
 */
object ClimateHudOverlay {

    private const val TAG = "ClimateHudOverlay"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var titleView: TextView? = null
    private var hintView: TextView? = null
    private var tempLabelView: TextView? = null
    private var tempValueView: TextView? = null
    private var fanLabelView: TextView? = null
    private var fanValueView: TextView? = null
    private var fanBarView: TextView? = null
    private var statusView: TextView? = null
    private var tempCardBg: GradientDrawable? = null
    private var fanCardBg: GradientDrawable? = null
    private var isShowing = false

    private enum class UiLang { ZH_CN, ZH_TW, EN }

    private data class Strings(
        val title: String,
        val hint: String,
        val tempLabel: String,
        val fanLabel: String,
        val loading: String,
        val fanOff: String,
        val fanLevelFmt: String
    )

    private fun resolveLang(ctx: Context): UiLang {
        val locale = try {
            val appLocales = AppCompatDelegate.getApplicationLocales()
            if (!appLocales.isEmpty && appLocales[0] != null) {
                appLocales[0]!!
            } else {
                ctx.resources.configuration.locales[0] ?: Locale.getDefault()
            }
        } catch (_: Throwable) {
            Locale.getDefault()
        }
        val tag = locale.toLanguageTag().lowercase(Locale.ROOT)
        return when {
            tag.startsWith("zh-tw") || tag.startsWith("zh-hk") ||
                tag.startsWith("zh-mo") || tag.contains("hant") -> UiLang.ZH_TW
            tag.startsWith("zh") -> UiLang.ZH_CN
            else -> UiLang.EN
        }
    }

    private fun stringsFor(lang: UiLang): Strings = when (lang) {
        UiLang.ZH_CN -> Strings(
            title = "空调盲操",
            hint = "音量调温 · 切歌调风 · 再按退出",
            tempLabel = "温度",
            fanLabel = "风量",
            loading = "读取空调状态...",
            fanOff = "关闭",
            fanLevelFmt = "%d 档"
        )
        UiLang.ZH_TW -> Strings(
            title = "空調盲操",
            hint = "音量調溫 · 切歌調風 · 再按退出",
            tempLabel = "溫度",
            fanLabel = "風量",
            loading = "讀取空調狀態...",
            fanOff = "關閉",
            fanLevelFmt = "%d 檔"
        )
        UiLang.EN -> Strings(
            title = "Climate Mode",
            hint = "Vol ± Temp · Track ± Fan · Mode Exit",
            tempLabel = "TEMP",
            fanLabel = "FAN",
            loading = "Reading climate state...",
            fanOff = "Off",
            fanLevelFmt = "Lv %d"
        )
    }

    fun show(statusHint: String? = null) {
        mainHandler.post { showOnMain(statusHint) }
    }

    fun updateValues(
        tempSetpoint: Int?,
        tempIsFahrenheit: Boolean?,
        fanLevel: Int?,
        acOn: Boolean?,
        statusNote: String?,
        highlightField: String? = null
    ) {
        mainHandler.post {
            if (!isShowing || rootView == null) return@post
            val ctx = rootView?.context ?: return@post
            val s = stringsFor(resolveLang(ctx))
            applyContent(s, tempSetpoint, tempIsFahrenheit, fanLevel, acOn, statusNote, highlightField)
        }
    }

    fun dismiss() {
        mainHandler.post { dismissOnMain() }
    }

    private fun showOnMain(statusHint: String?) {
        val service = KeepAliveAccessibilityService.getInstance() ?: return
        val s = stringsFor(resolveLang(service))
        if (isShowing && rootView != null) {
            applyContent(s, null, null, null, null, statusHint ?: s.loading, null)
            return
        }
        dismissOnMain()
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val card = buildCard(service, s)
        val lp = buildLayoutParams(service)
        var attached = false
        try {
            wm.addView(card, lp)
            attached = true
        } catch (t: Throwable) {
            if (lp.type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                try {
                    lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    wm.addView(card, lp)
                    attached = true
                } catch (fallbackErr: Throwable) {
                    Log.w(TAG, "addView fallback failed: ${fallbackErr.message}")
                }
            } else {
                Log.w(TAG, "addView failed: ${t.message}")
            }
        }
        if (!attached) {
            clearRefs()
            return
        }
        windowManager = wm
        rootView = card
        isShowing = true
        applyContent(s, null, null, null, null, statusHint ?: s.loading, null)
    }

    private fun dismissOnMain() {
        val wm = windowManager
        val view = rootView
        if (wm != null && view != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
                try {
                    wm.removeView(view)
                } catch (_: Throwable) {}
            }
        }
        clearRefs()
    }

    private fun clearRefs() {
        isShowing = false
        windowManager = null
        rootView = null
        titleView = null
        hintView = null
        tempLabelView = null
        tempValueView = null
        fanLabelView = null
        fanValueView = null
        fanBarView = null
        statusView = null
        tempCardBg = null
        fanCardBg = null
    }

    private fun applyContent(
        s: Strings,
        tempSetpoint: Int?,
        tempIsFahrenheit: Boolean?,
        fanLevel: Int?,
        acOn: Boolean?,
        statusNote: String?,
        highlightField: String?
    ) {
        if (tempSetpoint != null) {
            val unit = if (tempIsFahrenheit == true) "°F" else "°C"
            tempValueView?.text = "$tempSetpoint$unit"
        }
        if (fanLevel != null) {
            val clamped = fanLevel.coerceIn(0, 7)
            fanValueView?.text = if (clamped == 0 || acOn == false) {
                s.fanOff
            } else {
                String.format(Locale.US, s.fanLevelFmt, clamped)
            }
            val bar = buildString {
                for (i in 1..7) {
                    append(if (i <= clamped && acOn != false) '■' else '□')
                }
            }
            fanBarView?.text = bar
        }
        if (statusNote != null) {
            statusView?.text = statusNote
        }

        val activeBorder = 0xFF38BDF8.toInt()
        val idleBorder = 0x33FFFFFF
        val ctx = rootView?.context ?: return
        val strokeActive = dp(ctx, 2)
        val strokeIdle = dp(ctx, 1)
        tempCardBg?.setStroke(
            if (highlightField == "temp") strokeActive else strokeIdle,
            if (highlightField == "temp") activeBorder else idleBorder
        )
        fanCardBg?.setStroke(
            if (highlightField == "fan") strokeActive else strokeIdle,
            if (highlightField == "fan") activeBorder else idleBorder
        )
    }

    private fun buildLayoutParams(ctx: Context): WindowManager.LayoutParams {
        val canAppOverlay = OverlayPermissionChecker.isGranted(ctx)
        val type = if (canAppOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(ctx, 32)
        return lp
    }

    private fun buildCard(ctx: Context, s: Strings): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(ctx, 380)
            setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 14))
            background = GradientDrawable().apply {
                setColor(0xEE181B20.toInt())
                cornerRadius = dp(ctx, 18).toFloat()
                setStroke(dp(ctx, 2), 0xCC38BDF8.toInt())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = dp(ctx, 10).toFloat()
            }
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(ctx).apply {
            text = s.title
            setTextColor(0xFF38BDF8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
        }
        val tvHint = TextView(ctx).apply {
            text = s.hint
            setTextColor(0xFF9CA3AF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.END
        }
        header.addView(tvTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(tvHint)
        root.addView(header)

        val metrics = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val metricLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(ctx, 10)
        }

        val tempBg = metricBoxDrawable(ctx)
        val tempBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
            background = tempBg
        }
        val tvTempLabel = TextView(ctx).apply {
            text = s.tempLabel
            setTextColor(0xFF9CA3AF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        val tvTempVal = TextView(ctx).apply {
            text = "--°C"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setTypeface(typeface, Typeface.BOLD)
        }
        tempBox.addView(tvTempLabel)
        tempBox.addView(tvTempVal)

        val fanBg = metricBoxDrawable(ctx)
        val fanBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
            background = fanBg
        }
        val tvFanLabel = TextView(ctx).apply {
            text = s.fanLabel
            setTextColor(0xFF9CA3AF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        val tvFanVal = TextView(ctx).apply {
            text = "--"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setTypeface(typeface, Typeface.BOLD)
        }
        val tvFanBar = TextView(ctx).apply {
            text = "□□□□□□□"
            setTextColor(0xFF38BDF8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            letterSpacing = 0.12f
        }
        fanBox.addView(tvFanLabel)
        fanBox.addView(tvFanVal)
        fanBox.addView(tvFanBar)

        val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(ctx, 8)
        }
        val rightLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(ctx, 8)
        }
        metrics.addView(tempBox, leftLp)
        metrics.addView(fanBox, rightLp)
        root.addView(metrics, metricLp)

        val tvStatus = TextView(ctx).apply {
            text = s.loading
            setTextColor(0xFFD1D5DB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.VISIBLE
        }
        val statusLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(ctx, 8)
        }
        root.addView(tvStatus, statusLp)

        titleView = tvTitle
        hintView = tvHint
        tempLabelView = tvTempLabel
        tempValueView = tvTempVal
        fanLabelView = tvFanLabel
        fanValueView = tvFanVal
        fanBarView = tvFanBar
        statusView = tvStatus
        tempCardBg = tempBg
        fanCardBg = fanBg

        return root
    }

    private fun metricBoxDrawable(ctx: Context): GradientDrawable = GradientDrawable().apply {
        setColor(0xFF232830.toInt())
        cornerRadius = dp(ctx, 12).toFloat()
        setStroke(dp(ctx, 1), 0x33FFFFFF)
    }

    private fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            ctx.resources.displayMetrics
        ).toInt()
}
