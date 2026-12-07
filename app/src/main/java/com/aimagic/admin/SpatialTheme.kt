package com.aimagic.admin

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.content.res.AssetManager
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import org.json.JSONArray
import org.json.JSONObject

internal class Palette(val id: String, val name: String, val dark: Boolean, private val tokens: JSONObject) {
    val bg = color("background")
    val surface = color("card")
    val ink = color("foreground")
    val muted = color("muted-foreground")
    val accent = color("primary")
    val accentInk = color("primary-foreground")
    val soft = color("accent")
    val line = color("border")
    val input = color("input")
    val ring = color("ring")
    val warning = color("warning")
    val danger = color("destructive")
    val success = color("success")
    val info = color("info")
    val glass = color("surface-glass")
    val edge = color("glass-edge")
    val rim = color("glass-border")
    val shadow = color("shadow-color")
    val orbs = listOf(color("orb-a"), color("orb-b"), color("orb-c"))

    fun surfaceColor(level: Int) = glass.opacity(tokens.getDouble("glass-alpha-${level}").toFloat())

    private fun color(name: String): Int {
        val parts = tokens.getString(name).split('/')
        val hsl = parts[0].trim().split(Regex("\\s+")).map { it.removeSuffix("%").toFloat() }
        val color = ColorUtils.HSLToColor(floatArrayOf(hsl[0], hsl[1] / 100f, hsl[2] / 100f))
        return color.opacity(parts.getOrNull(1)?.trim()?.toFloat() ?: 1f)
    }
}

internal class FrontendThemes(assets: AssetManager) {
    private val palettes = assets.open("frontend-palettes.json").bufferedReader().use {
        JSONArray(it.readText()).objects().map { item ->
            Palette(item.getString("id"), item.getString("name"), item.getBoolean("dark"), item.getJSONObject("tokens"))
        }
    }

    val choices = listOf("System") + palettes.map(Palette::name)

    fun resolve(selection: String, systemDark: Boolean): Palette {
        val resolved = if (selection == "System") (if (systemDark) "Dark" else "Light") else selection
        return palettes.firstOrNull { it.name == resolved } ?: palettes.first()
    }
}

internal class BrandFonts(private val assets: AssetManager) {
    private val fonts = mutableMapOf<Pair<Boolean, Int>, Typeface>()

    fun typeface(heading: Boolean, weight: Int): Typeface = fonts.getOrPut(heading to weight) {
        Typeface.Builder(assets, if (heading) "fonts/outfit.ttf" else "fonts/inter.ttf")
            .setFontVariationSettings("'wght' ${weight}")
            .setWeight(weight)
            .build() ?: Typeface.create(if (weight >= 600) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }
}

internal fun Int.opacity(fraction: Float): Int =
    ColorUtils.setAlphaComponent(this, (fraction.coerceIn(0f, 1f) * 255).toInt())

internal fun shape(color: Int, radius: Int, stroke: Int? = null, width: Int = 1) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        if (stroke != null) setStroke(width, stroke)
    }

internal fun spatialSurface(palette: Palette, level: Int, radius: Int, solid: Boolean = false): Drawable {
    val base = shape(if (solid) palette.surface else palette.surfaceColor(level), radius, palette.rim)
    val highlight = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.edge, Color.TRANSPARENT, Color.TRANSPARENT)
    ).apply {
        cornerRadius = radius.toFloat()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            setColors(intArrayOf(palette.edge, Color.TRANSPARENT, Color.TRANSPARENT), floatArrayOf(0f, .045f, 1f))
        }
    }
    return LayerDrawable(arrayOf(base, highlight)).apply { setLayerInset(1, 1, 1, 1, 1) }
}

internal fun touchSurface(base: Drawable, palette: Palette, radius: Int) =
    RippleDrawable(ColorStateList.valueOf(palette.accent.opacity(.12f)), base, shape(Color.WHITE, radius))

internal class AmbientCanvas(private val palette: Palette, private val spacing: Int, private val dots: Boolean) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lights = emptyList<RadialGradient>()

    override fun onBoundsChange(bounds: Rect) {
        val width = bounds.width().toFloat().coerceAtLeast(1f)
        val height = bounds.height().toFloat().coerceAtLeast(1f)
        val radius = maxOf(width, height * .7f)
        val points = listOf(.08f to -.1f, 1f to .1f, .6f to 1.1f)
        lights = points.zip(palette.orbs).map { (point, color) ->
            RadialGradient(width * point.first, height * point.second, radius,
                intArrayOf(color, color.opacity(0f)), floatArrayOf(0f, .64f), Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        paint.shader = null
        paint.color = palette.bg
        canvas.drawRect(bounds, paint)
        lights.forEach { light ->
            paint.shader = light
            canvas.drawRect(bounds, paint)
        }
        paint.shader = null
        if (dots) {
            paint.color = palette.line.opacity(if (palette.dark) .18f else .30f)
            for (x in 0..bounds.right step spacing) {
                for (y in 0..bounds.bottom step spacing) canvas.drawCircle(x.toFloat(), y.toFloat(), 1f, paint)
            }
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity hint")
    override fun getOpacity() = PixelFormat.OPAQUE
}

internal object SpatialMotion {
    val easing = PathInterpolator(.22f, 1f, .36f, 1f)

    fun appear(view: View, offset: Float, duration: Long = 500, scale: Float = 1f, delay: Long = 0) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        view.alpha = 0f
        view.translationY = offset
        view.scaleX = scale
        view.scaleY = scale
        view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(easing).setDuration(duration).setStartDelay(delay).start()
    }

    fun float(view: View, distance: Float) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val flight = ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 0f, -distance, 0f).apply {
            duration = 3000
            repeatCount = ValueAnimator.INFINITE
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { flight.start() }
            override fun onViewDetachedFromWindow(v: View) { flight.cancel() }
        })
        if (view.isAttachedToWindow) flight.start()
    }

    fun press(view: View, scale: Float = .97f, lift: Float = 0f) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        fun transition(target: Float, y: Float): Animator =
            android.animation.AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(view, View.SCALE_X, target),
                    ObjectAnimator.ofFloat(view, View.SCALE_Y, target),
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, y)
                )
                duration = 200
                interpolator = easing
            }
        view.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled), transition(scale, lift))
            addState(intArrayOf(), transition(1f, 0f))
        }
    }
}

internal enum class SpatialIcon(vararg val paths: String) {
    DOWNLOAD("M12 3v12", "m7 10 5 5 5-5", "M4 17v4h16v-4"),
    PACKAGE("M21 8v8l-9 5-9-5V8l9-5z", "m3 8 9 5 9-5", "M12 13v8", "m7 5.8 9 5.1"),
    SEARCH("M21 21l-4.3-4.3", "M19 11a8 8 0 1 1-16 0 8 8 0 0 1 16 0z"),
    FILTER("M4 7h16", "M7 12h10", "M10 17h4"),
    COMPOSE("M12 20h9", "m16 4 4 4", "M4 20l4-.8L20 7l-3-3L4.8 16z"),
    SLIDERS("M4 6h4m4 0h8M4 12h10m4 0h2M4 18h2m4 0h10", "M8 4v4m6 2v4m-8 2v4"),
    SHIELD("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.68-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.5 3.8 17 5 19 5a1 1 0 0 1 1 1z"),
    GRID("M3 3h7v9H3z", "M14 3h7v5h-7z", "M14 12h7v9h-7z", "M3 16h7v5H3z"),
    USERS("M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2", "M20 21v-2a4 4 0 0 0-3-3.87", "M15 3.13a4 4 0 0 1 0 7.75", "M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0z"),
    SUPPORT("M21 11.5a8.38 8.38 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.38 8.38 0 0 1-3.8-.9L3 21l1.9-5.7a8.38 8.38 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.38 8.38 0 0 1 3.8-.9h.5a8.48 8.48 0 0 1 8 8z"),
    CHART("M3 3v18h18", "M8 16v-3", "M13 16V8", "M18 16V5"),
    MENU("M4 6h16", "M4 12h16", "M4 18h16"),
    BACK("m12 19-7-7 7-7", "M5 12h14"),
    NEXT("m9 18 6-6-6-6"),
    REFRESH("M20 7v5h-5", "M4 17v-5h5", "M6.1 8a7 7 0 0 1 11.7-2l2.2 6", "M4 12l2.2 6A7 7 0 0 0 17.9 16"),
    ACTIVITY("M22 12h-4l-3 9-6-18-3 9H2"),
    HEART("M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78L12 21.23l8.84-8.84a5.5 5.5 0 0 0 0-7.78z")
}

internal class IconDrawable(icon: SpatialIcon, color: Int) : Drawable() {
    private val paths = icon.paths.map(PathParser::createPathFromPathData)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.85f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paths.forEach { canvas.drawPath(it, paint) }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity hint")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
