package com.umbra.hooks.update

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Umbra-owned update dialog, Compact layout: download tile beside the title
 * and versions, a small changelog card, Ignore / Update at the end.
 * Fixed Umbra identity colors (dark/light by night mode), platform views only
 * so it renders inside any scoped app without module resources.
 */
internal object UpdateDialog {
    private data class Palette(
        val surface: Int, val border: Int, val text: Int, val secondary: Int,
        val accent: Int, val onAccent: Int, val tileBg: Int, val tileTint: Int,
        val cardBg: Int, val cardBorder: Int, val success: Int,
    )

    private fun palette(dark: Boolean): Palette = if (dark) Palette(
        surface = 0xFF23252D.toInt(), border = 0xFF30343E.toInt(),
        text = 0xFFE8E9F1.toInt(), secondary = 0xFFA0A4B2.toInt(),
        accent = 0xFFB9C8EE.toInt(), onAccent = 0xFF1E2C4E.toInt(),
        tileBg = 0xFF31456E.toInt(), tileTint = 0xFFC3D2F5.toInt(),
        cardBg = 0xFF17181D.toInt(), cardBorder = 0xFF343843.toInt(),
        success = 0xFF86EFAC.toInt(),
    ) else Palette(
        surface = 0xFFFFFFFF.toInt(), border = 0xFFE2E6F0.toInt(),
        text = 0xFF1C2130.toInt(), secondary = 0xFF6B7284.toInt(),
        accent = 0xFF425B88.toInt(), onAccent = Color.WHITE,
        tileBg = 0xFFDBE4F7.toInt(), tileTint = 0xFF425B88.toInt(),
        cardBg = 0xFFF1F3F9.toInt(), cardBorder = 0xFFDDE3EF.toInt(),
        success = 0xFF15803D.toInt(),
    )

    /** Live handle so the install flow can report progress in the dialog. */
    internal class Handle internal constructor(
        val dialog: Dialog,
        private val setStatus: (String?) -> Unit,
        private val setButton: (String, Boolean) -> Unit,
        private val setIgnore: (String) -> Unit,
    ) {
        fun progress(percent: Int) { setStatus(null); setButton("Downloading $percent%", false) }
        fun installing() { setStatus(null); setButton("Installing…", false) }
        fun error(message: String) { setStatus(message); setButton("Retry", true); setIgnore("Close") }
    }

    fun show(activity: Activity, installed: String, update: AppUpdate, onUpdate: () -> Unit): Dialog =
        showHandle(activity, installed, update, onUpdate).dialog

    fun showHandle(activity: Activity, installed: String, update: AppUpdate,
                   onUpdate: () -> Unit, onIgnore: () -> Unit = {}): Handle {
        val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val context = ContextThemeWrapper(activity, if (dark)
            android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        val colors = palette(dark)
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
        fun ripple(content: GradientDrawable, radius: Int) = RippleDrawable(
            ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x22000000),
            content, rounded(Color.WHITE, radius))
        fun label(value: CharSequence, size: Float, color: Int, bold: Boolean = false) =
            TextView(context).apply {
                text = value
                textSize = size
                setTextColor(color)
                if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                includeFontPadding = false
            }

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)

        val root = LinearLayout(context).apply {
            // English-only UI: keep LTR under RTL locales, matching UmbraTheme.
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(18))
            background = rounded(colors.surface, 28, colors.border)
        }

        // Header: download tile beside title + versions.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tile = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = rounded(colors.tileBg, 20)
            addView(GlyphView(context, Glyph.DOWNLOAD, colors.tileTint, 2.1f),
                LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        header.addView(tile, LinearLayout.LayoutParams(dp(64), dp(64)))
        val titleBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(label("Umbra update available", 19f, colors.text, bold = true))
        val versions = SpannableStringBuilder("v" + installed.removePrefix("v") + "  →  ")
        val start = versions.length
        versions.append(update.tag)
        versions.setSpan(ForegroundColorSpan(colors.success), start, versions.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        versions.setSpan(StyleSpan(Typeface.BOLD), start, versions.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        titleBlock.addView(label(versions, 14f, colors.secondary).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(5) })
        header.addView(titleBlock, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
        root.addView(header)

        // Changelog card sized to its content and centered, not full width.
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(13), dp(18), dp(13))
            background = ripple(rounded(colors.cardBg, 18, colors.cardBorder), 18)
            isClickable = true
            isFocusable = true
            setOnClickListener { openChangelog(activity, installed, update) }
            addView(GlyphView(context, Glyph.NOTE, colors.accent, 2f),
                LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(label("View changelog", 15f, colors.text, bold = true),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(12); marginEnd = dp(10) })
            addView(GlyphView(context, Glyph.CHEVRON, colors.accent, 2.1f),
                LinearLayout.LayoutParams(dp(18), dp(18)))
        }
        root.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16); gravity = Gravity.CENTER_HORIZONTAL })

        // Actions at the end: quiet Ignore, filled Update pill with icon.
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val status = label("", 13f, colors.secondary).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        root.addView(status, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        val ignoreLabel = label("Ignore", 15f, colors.accent, bold = true)
        val ignore = ignoreLabel.apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = ripple(rounded(Color.TRANSPARENT, 25), 25)
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss(); onIgnore() }
        }
        actions.addView(ignore)
        val updateLabel = label("Update", 15f, colors.onAccent, bold = true)
        var updateEnabled = true
        val updateButton = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(14), dp(28), dp(14))
            background = ripple(rounded(colors.accent, 25), 25)
            isClickable = true
            isFocusable = true
            setOnClickListener { if (updateEnabled) onUpdate() }
            addView(GlyphView(context, Glyph.DOWNLOAD, colors.onAccent, 2.2f),
                LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(updateLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(9) })
        }
        actions.addView(updateButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        root.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
        }
        try {
            dialog.show()
            dialog.window?.setLayout(minOf(dp(380),
                (context.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(220))),
                WindowManager.LayoutParams.WRAP_CONTENT)
        } catch (error: Throwable) {
            runCatching { dialog.dismiss() }
            throw error
        }
        return Handle(dialog,
            setStatus = { message ->
                status.text = message.orEmpty()
                status.visibility = if (message == null) View.GONE else View.VISIBLE
            },
            setButton = { text, enabled ->
                updateLabel.text = text
                updateEnabled = enabled
                updateButton.alpha = if (enabled) 1f else 0.65f
                updateButton.isClickable = enabled
            },
            setIgnore = { ignoreLabel.text = it })
    }

    fun openRelease(activity: Activity, update: AppUpdate) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.url))) }
    }

    private fun openChangelog(activity: Activity, installed: String, update: AppUpdate) {
        val url = UpdateRules.changelogUrl(installed, update)
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { openRelease(activity, update) }
    }

    /** Tabler outline glyphs on a 24-unit grid, stroked like the preview SVG. */
    private enum class Glyph(val paths: List<List<FloatArray>>) {
        DOWNLOAD(listOf(
            listOf(floatArrayOf(4f, 17f), floatArrayOf(4f, 19f), floatArrayOf(6f, 21f),
                floatArrayOf(18f, 21f), floatArrayOf(20f, 19f), floatArrayOf(20f, 17f)),
            listOf(floatArrayOf(7f, 11f), floatArrayOf(12f, 16f), floatArrayOf(17f, 11f)),
            listOf(floatArrayOf(12f, 4f), floatArrayOf(12f, 16f)),
        )),
        NOTE(listOf(
            listOf(floatArrayOf(14f, 3f), floatArrayOf(14f, 7f), floatArrayOf(18f, 7f)),
            listOf(floatArrayOf(17f, 21f), floatArrayOf(7f, 21f), floatArrayOf(5f, 19f),
                floatArrayOf(5f, 5f), floatArrayOf(7f, 3f), floatArrayOf(14f, 3f),
                floatArrayOf(19f, 8f), floatArrayOf(19f, 19f), floatArrayOf(17f, 21f)),
            listOf(floatArrayOf(9f, 13f), floatArrayOf(15f, 13f)),
            listOf(floatArrayOf(9f, 17f), floatArrayOf(13f, 17f)),
        )),
        CHEVRON(listOf(
            listOf(floatArrayOf(9f, 6f), floatArrayOf(15f, 12f), floatArrayOf(9f, 18f)),
        )),
    }

    private class GlyphView(
        context: Context,
        private val glyph: Glyph,
        private val tint: Int,
        private val strokeUnits: Float,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val scale = minOf(width, height) / 24f
            val save = canvas.save()
            canvas.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
            canvas.scale(scale, scale)
            paint.color = tint
            paint.strokeWidth = strokeUnits
            glyph.paths.forEach { points ->
                val path = Path()
                points.forEachIndexed { index, point ->
                    if (index == 0) path.moveTo(point[0], point[1])
                    else path.lineTo(point[0], point[1])
                }
                canvas.drawPath(path, paint)
            }
            canvas.restoreToCount(save)
        }
    }
}
