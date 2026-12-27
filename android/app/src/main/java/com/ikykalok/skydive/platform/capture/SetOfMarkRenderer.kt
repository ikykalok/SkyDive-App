package com.ikykalok.skydive.platform.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import java.io.ByteArrayOutputStream

/**
 * OpenAI-Skydive-Grade Set-of-Mark (SoM) Visual Grounding (`SkyDive v1.0.4`):
 * Draws crisp high-contrast numbered bounding boxes ([1], [2], ...) onto a
 * COPY of the screen JPEG sent ONLY to the Vision LLM.
 * The user's real phone screen remains 100% clean, while the AI can literally SEE
 * every button/search icon/tab badge and output exact `tap #N` or `type #N "..."`!
 */
object SetOfMarkRenderer {

    fun render(
        rawJpeg: ByteArray?,
        nodes: List<UiElementNode>,
        screenWidth: Int,
        screenHeight: Int,
        quality: Int = 72
    ): ByteArray? {
        if (rawJpeg == null || nodes.isEmpty()) return rawJpeg
        val decoded = runCatching { BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size) }.getOrNull()
            ?: return rawJpeg
        val mutable = runCatching { decoded.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        decoded.recycle()
        if (mutable == null) return rawJpeg

        return try {
            val canvas = Canvas(mutable)
            val sx = mutable.width.toFloat() / screenWidth.coerceAtLeast(1)
            val sy = mutable.height.toFloat() / screenHeight.coerceAtLeast(1)

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#034F46")
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
            }
            val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#034F46")
                style = Paint.Style.FILL
            }
            val badgeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FAF8F0")
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
            }
            val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FAF8F0")
                textSize = 18f
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }

            for (node in nodes.take(48)) {
                if (node.isPassword) continue
                val l = (node.bounds.left * sx).coerceIn(2f, mutable.width - 6f)
                val t = (node.bounds.top * sy).coerceIn(2f, mutable.height - 6f)
                val r = (node.bounds.right * sx).coerceIn(l + 4f, mutable.width - 2f)
                val b = (node.bounds.bottom * sy).coerceIn(t + 4f, mutable.height - 2f)
                canvas.drawRect(l, t, r, b, boxPaint)

                val tag = node.id.toString()
                val tw = badgeText.measureText(tag).coerceAtLeast(16f) + 10f
                val bx = l.coerceIn(0f, mutable.width - tw - 2f)
                val by = (t - 20f).coerceIn(2f, mutable.height - 24f)
                val pill = RectF(bx, by, bx + tw, by + 20f)
                canvas.drawRoundRect(pill, 6f, 6f, badgeBg)
                canvas.drawRoundRect(pill, 6f, 6f, badgeBorder)
                canvas.drawText(tag, pill.centerX(), pill.bottom - 4.5f, badgeText)
            }

            val out = ByteArrayOutputStream()
            mutable.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 88), out)
            out.toByteArray()
        } catch (_: Exception) {
            rawJpeg
        } finally {
            runCatching { mutable.recycle() }
        }
    }
}
