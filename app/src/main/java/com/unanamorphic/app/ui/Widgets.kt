package com.unanamorphic.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.unanamorphic.app.model.ParamSpec

/** Cinematic dark palette shared by every screen. */
object UiColors {
    val ink = Color.rgb(8, 10, 15)
    val panel = Color.rgb(16, 20, 28)
    val panelLight = Color.rgb(24, 30, 41)
    val stroke = Color.rgb(44, 54, 72)
    val accent = Color.rgb(77, 163, 255)      // coating-blue flare
    val accentDim = Color.rgb(33, 52, 82)
    val amber = Color.rgb(255, 179, 71)
    val textHi = Color.rgb(238, 243, 250)
    val textMid = Color.rgb(163, 176, 196)
    val textLow = Color.rgb(104, 118, 139)
    val danger = Color.rgb(255, 107, 107)
}

object Ui {

    fun dp(context: Context, v: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics
        ).toInt()

    fun glassBg(fill: Int, stroke: Int? = null, radiusDp: Float = 14f, context: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) setStroke(dp(context, 1f), stroke)
        }

    fun label(context: Context, text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun sectionTitle(context: Context, text: String): TextView = label(
        context, text.uppercase(), 11f, UiColors.accent, bold = true
    ).apply {
        letterSpacing = 0.18f
        setPadding(0, dp(context, 14f), 0, dp(context, 6f))
    }

    fun hintText(context: Context, text: String): TextView =
        label(context, text, 11f, UiColors.textLow).apply {
            setPadding(0, 0, 0, dp(context, 4f))
        }

    fun primaryButton(context: Context, text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(6, 12, 20))
            gravity = Gravity.CENTER
            background = glassBg(UiColors.accent, null, 12f, context)
            setPadding(dp(context, 18f), dp(context, 12f), dp(context, 18f), dp(context, 12f))
            isClickable = true
            setOnClickListener { onClick() }
        }.also { SpringPress.attach(it) }

    fun ghostButton(context: Context, text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(UiColors.textHi)
            gravity = Gravity.CENTER
            background = glassBg(UiColors.panelLight, UiColors.stroke, 12f, context)
            setPadding(dp(context, 16f), dp(context, 10f), dp(context, 16f), dp(context, 10f))
            isClickable = true
            setOnClickListener { onClick() }
        }.also { SpringPress.attach(it) }

    /** Pill chip whose selected state the caller refreshes via [stylePill]. */
    fun pill(context: Context, text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(context, 12f), dp(context, 7f), dp(context, 12f), dp(context, 7f))
            isClickable = true
            setOnClickListener { onClick() }
            stylePill(this, false, context)
        }.also { SpringPress.attach(it) }

    fun stylePill(view: TextView, selected: Boolean, context: Context) {
        if (selected) {
            view.background = glassBg(UiColors.accent, null, 20f, context)
            view.setTextColor(Color.rgb(6, 12, 20))
        } else {
            view.background = glassBg(UiColors.panelLight, UiColors.stroke, 20f, context)
            view.setTextColor(UiColors.textMid)
        }
    }
}

/**
 * One labelled slider row driven by a [ParamSpec]. Value <-> SeekBar progress
 * mapping is linear over 1000 steps; [setValue] refreshes without firing the
 * change callback (used after preset loads).
 */
class SliderRow(
    context: Context,
    private val spec: ParamSpec,
    initial: Float,
    private val onChange: (Float) -> Unit
) : LinearLayout(context) {

    private val valueLabel: TextView =
        Ui.label(context, spec.format(initial), 12f, UiColors.accent, bold = true).apply {
            typeface = Typeface.create("monospace", Typeface.BOLD)
        }
    private val labelPop = SpringValue(1f) { v ->
        valueLabel.scaleX = v
        valueLabel.scaleY = v
    }
    private val seekBar: SeekBar = SeekBar(context)
    private var fromUser = false

    val value: Float get() = spec.min + (seekBar.progress / 1000f) * (spec.max - spec.min)

    init {
        orientation = VERTICAL
        setPadding(0, Ui.dp(context, 4f), 0, Ui.dp(context, 8f))

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val title = Ui.label(context, spec.title, 13f, UiColors.textHi).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(title)
        titleRow.addView(valueLabel)
        addView(titleRow)
        addView(Ui.hintText(context, spec.hint))

        seekBar.apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(UiColors.accent)
            thumbTintList = ColorStateList.valueOf(UiColors.accent)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 34f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seek: SeekBar?) { fromUser = true }
                override fun onStopTrackingTouch(seek: SeekBar?) {
                    fromUser = false
                    // tactile confirmation: value pops, spring-settles to 1
                    labelPop.snapTo(1.22f)
                    labelPop.animateTo(1f, response = 0.38f, damping = 0.48f)
                }
                override fun onProgressChanged(seek: SeekBar?, progress: Int, fromTouch: Boolean) {
                    val v = value
                    valueLabel.text = spec.format(v)
                    if (fromTouch) onChange(v)
                }
            })
        }
        addView(seekBar)
        setValue(initial, fireCallback = false)
    }

    fun setValue(v: Float, fireCallback: Boolean = false) {
        val clamped = v.coerceIn(spec.min, spec.max)
        val progress = (((clamped - spec.min) / (spec.max - spec.min)) * 1000f)
            .toInt().coerceIn(0, 1000)
        seekBar.progress = progress
        valueLabel.text = spec.format(value)
        if (fireCallback) onChange(value)
    }
}
