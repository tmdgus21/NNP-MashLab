package com.potatomeet.app.ui.face.screens

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun PotatoFarm(modifier: Modifier, harvesting: Boolean, harvested: Boolean = false) {
    val lift by animateFloatAsState(
        targetValue = if (harvesting || harvested) 1f else 0f,
        animationSpec = keyframes {
            durationMillis = 820
            -0.08f at 150
            1.08f at 620 using FastOutSlowInEasing
        },
        label = "감자 수확",
    )
    val field = remember { PotatoField() }
    Canvas(modifier.clip(RoundedCornerShape(14.dp))) {
        drawIntoCanvas { field.draw(it.nativeCanvas, size.width, size.height, lift) }
    }
}

// The landing page's seeded stones, nine-point potato outlines, faces and palette.
private class PotatoField {
    private var seed = 7L
    private fun random(): Float {
        seed = seed * 16807 % 2147483647
        return seed.toFloat() / 2147483647
    }

    private data class Stone(val x: Float, val y: Float, val r: Float, val light: Boolean)
    private val stones = List(46) { Stone(random(), random(), 2 + random() * 7, random() > .5f) }
    private val grass = List(90) { random() to (5 + random() * 9) }
    private val shapes = List(6) { List(9) { .86f + random() * .24f } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sky = LinearGradient(0f, 0f, 0f, 75f, 0xff8ccbec.toInt(), 0xffd9f0f7.toInt(), Shader.TileMode.CLAMP)
    private val earth = LinearGradient(0f, 75f, 0f, 170f, 0xff7a4b28.toInt(), 0xff24140a.toInt(), Shader.TileMode.CLAMP)
    private val skin = RadialGradient(-.4f, -.4f, 1.55f, 0xffecc27a.toInt(), 0xff9a6430.toInt(), Shader.TileMode.CLAMP)

    private fun fill(color: Int, shader: Shader? = null): Paint = paint.apply {
        style = Paint.Style.FILL
        this.color = color
        this.shader = shader
    }

    private fun stroke(color: Int, width: Float): Paint = fill(color).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
    }

    fun draw(c: Canvas, width: Float, height: Float, lift: Float) {
        if (width <= 0 || height <= 0) return
        c.save()
        // Uniform scaling keeps the potatoes round on both compact and wide screens.
        val scale = height / 170f
        c.scale(scale, scale)
        val w = width / scale
        c.drawRect(0f, 0f, w, 76f, fill(Color.WHITE, sky))
        c.drawCircle(w * .80f, 24f, 13f, fill(0xfffff4c9.toInt()))
        listOf(0xffa7c991.toInt(), 0xff79ad5f.toInt()).forEachIndexed { layer, color ->
            val hill = Path().apply {
                moveTo(0f, 76f)
                for (i in 0..42) {
                    val x = i / 42f
                    lineTo(w * x, 61f + layer * 7 - sin(x * 6 + layer * 2) * (5 - layer))
                }
                lineTo(w, 76f)
                close()
            }
            c.drawPath(hill, fill(color))
        }
        c.drawRect(0f, 75f, w, 170f, fill(Color.WHITE, earth))
        for (i in 1..4) {
            val line = Path()
            for (j in 0..36) {
                val x = w * j / 36f
                val y = 75f + i * 19 + sin(x / 60 + i) * 3
                if (j == 0) line.moveTo(x, y) else line.lineTo(x, y)
            }
            c.drawPath(line, stroke(0x24000000, 1f))
        }
        for (s in stones) {
            val x = s.x * w
            val y = 87 + s.y * 78
            c.drawOval(x-s.r, y-s.r*.65f, x+s.r, y+s.r*.65f, fill(if (s.light) 0x1fffe6be else 0x33000000))
        }
        c.drawRect(0f, 73f, w, 80f, fill(0xff5e9b43.toInt()))
        grass.forEach { (u, h) ->
            val x = w * u
            c.drawPath(Path().apply { moveTo(x-2,75f); lineTo(x,75-h*.55f); lineTo(x+2,75f) }, stroke(0xff4d8a35.toInt(),1.3f))
        }
        val r = minOf(w / 14, 23f)
        for (i in 0 until 5) {
            val hero = i == 2
            val rise = if (hero) lift else 0f
            val x = (i + .5f) * w / 5
            val base = 99f + (i % 2) * 6
            c.drawOval(x-r*.85f, base+9, x+r*.85f, base+15, fill(0x47000000))
            c.save()
            c.translate(x, base - rise * 52f)
            c.scale(r, r)
            c.rotate(if (hero) -6f * lift else (i-2)*2f)
            potato(c, if (hero) 0 else i + 1, rise)
            c.restore()
        }
        c.restore()
    }

    private fun potato(c: Canvas, shape: Int, joy: Float) {
        val f = shapes[shape]
        val x = FloatArray(9) { (cos(it * 2 * PI / 9) * 1.18 * f[it]).toFloat() }
        val y = FloatArray(9) { (sin(it * 2 * PI / 9) * .88 * f[it]).toFloat() }
        val body = Path().apply {
            moveTo((x.last()+x[0])/2, (y.last()+y[0])/2)
            for (i in x.indices) {
                val next = (i+1) % x.size
                quadTo(x[i], y[i], (x[i]+x[next])/2, (y[i]+y[next])/2)
            }
            close()
        }
        val stem = Path().apply { moveTo(0f,-.64f); quadTo(.14f,-1.31f,.03f,-1.71f) }
        c.drawPath(stem, stroke(0xff3f9a3c.toInt(),.12f))
        for (side in listOf(-1,1)) {
            c.save()
            c.rotate(-29f * side, side*.19f, -1.42f)
            c.drawOval(side*.19f-.26f,-1.54f,side*.19f+.26f,-1.30f,fill(0xff4fae46.toInt()))
            c.restore()
        }
        c.drawPath(body, fill(Color.WHITE, skin))
        for (k in 0 until 4) {
            c.drawCircle(cos(k*1.7f+shape)*.7f,sin(k*2.3f+shape)*.5f,.06f,fill(0x735a3214))
        }
        val face = 0xff2a180c.toInt()
        c.drawCircle(-.30f,-.12f,.1f,fill(face))
        c.drawCircle(.30f,-.12f,.1f,fill(face))
        val smile = .19f + .07f * joy
        c.drawArc(-smile,.08f-smile,smile,.08f+smile,27f,126f,false,stroke(face,.08f))
    }
}
