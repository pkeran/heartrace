package app.freebudsfinder.screen

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal object Palette {
    const val background = 0xfff1f6f5.toInt()
    const val surface = 0xffffffff.toInt()
    const val ink = 0xff182b28.toInt()
    const val muted = 0xff46605b.toInt()
    const val teal = 0xff00665b.toInt()
    const val dark = 0xff11443d.toInt()
    const val mint = 0xffd9f1eb.toInt()
}

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

internal fun Context.rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

internal fun Context.label(value: String, sp: Float = 15f, color: Int = Palette.ink, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = value
        textSize = sp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(context.dp(2).toFloat(), 1f)
    }

internal fun Context.action(value: String, primary: Boolean = false, action: () -> Unit): Button = Button(this).apply {
    text = value
    textSize = 14f
    isAllCaps = false
    minHeight = dp(48)
    minimumHeight = dp(48)
    setPadding(dp(12), dp(6), dp(12), dp(6))
    val fill = if (primary) Palette.teal else Palette.mint
    val foreground = if (primary) Palette.surface else Palette.dark
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(0xff768680.toInt(), foreground)))
    background = RippleDrawable(ColorStateList.valueOf(0x2200614f), rounded(fill, 12), null)
    gravity = Gravity.CENTER
    setOnClickListener { v -> if (v.isEnabled) action() }
}

internal fun LinearLayout.item(view: View, top: Int = 0) {
    addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(top)
    })
}

internal fun LinearLayout.split(vararg views: View, top: Int = 0) {
    item(context.row().apply {
        for ((index, view) in views.withIndex()) {
            addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = context.dp(8)
            })
        }
    }, top)
}

internal fun Context.card(): LinearLayout = column().apply {
    background = rounded(Palette.surface, 16)
    setPadding(dp(16), dp(15), dp(16), dp(15))
}

internal fun Activity.openLink(uri: Uri): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, uri)); true
} catch (_: ActivityNotFoundException) { false }
