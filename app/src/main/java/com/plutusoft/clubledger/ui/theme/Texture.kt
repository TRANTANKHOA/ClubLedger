package com.plutusoft.clubledger.ui.theme

import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.plutusoft.clubledger.R

/**
 * Brand canvas: surface background color with the laid ledger-paper
 * texture painted over it, matching docs/ exactly (tile tex_ledger,
 * 768px = 256dp at @3x, pigment flipped for dark theme). Concept-named
 * so material swaps don't rename call sites.
 *
 * Cost: one flat-color fill plus one shader-tiled quad per screen — no
 * allocations after [remember], no per-frame work. Use anywhere a screen
 * paints its root background.
 */
fun Modifier.paperBackground(): Modifier = composed {
    val dark = isSystemInDarkTheme()
    val base = MaterialTheme.colorScheme.background
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val grainPaint = remember(dark, density) {
        val resId = if (dark) R.drawable.tex_ledger_light else R.drawable.tex_ledger
        val tile = android.graphics.BitmapFactory.decodeResource(context.resources, resId)
        val shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        // 768 bitmap px should cover 256dp: scale = (256dp in px) / 768.
        val scale = 256f * density / tile.width
        shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
        Paint().apply {
            this.shader = shader
            isDither = true
        }
    }
    background(base).drawBehind {
        drawContext.canvas.nativeCanvas.drawRect(
            0f, 0f, size.width, size.height, grainPaint
        )
    }
}
