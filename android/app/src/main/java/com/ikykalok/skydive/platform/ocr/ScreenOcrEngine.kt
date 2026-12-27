package com.ikykalok.skydive.platform.ocr

import android.graphics.BitmapFactory
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * On-device Google ML Kit OCR (Latin + Devanagari/Hindi) inspired by Valen-Team/open-skydive.
 * Extracts visible text bounding boxes from screenshots when Accessibility misses custom canvas,
 * WebView, image-button, or game UI labels. Zero network traffic — runs 100% offline!
 */
object ScreenOcrEngine {
    private val latinClient by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val devanagariClient by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    /**
     * Recognizes visible text elements from a JPEG screen frame and scales bounds to display pixels.
     * Merges only non-overlapping OCR nodes onto existing Accessibility nodes (up to #48 total).
     */
    suspend fun mergeOcrNodes(
        jpegBytes: ByteArray?,
        existingNodes: List<UiElementNode>,
        screenWidth: Int,
        screenHeight: Int,
        currentPackage: String,
        includeDevanagari: Boolean = true
    ): List<UiElementNode> {
        if (jpegBytes == null || existingNodes.size >= 48) return existingNodes
        val bmp = runCatching { BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) }.getOrNull()
            ?: return existingNodes
        return try {
            val image = InputImage.fromBitmap(bmp, 0)
            val sx = screenWidth.toFloat() / bmp.width.coerceAtLeast(1)
            val sy = screenHeight.toFloat() / bmp.height.coerceAtLeast(1)

            val ocrItems = mutableListOf<Pair<String, Rect>>()
            ocrItems.addAll(recognize(latinClient, image, sx, sy))
            if (includeDevanagari && ocrItems.size < 20) {
                ocrItems.addAll(recognize(devanagariClient, image, sx, sy))
            }

            val merged = existingNodes.toMutableList()
            var nextId = (existingNodes.maxOfOrNull { it.id } ?: 0) + 1
            for ((label, rect) in ocrItems) {
                if (nextId > 48) break
                val clean = label.trim().replace("\n", " ").take(64)
                if (clean.length < 2) continue
                val overlapsExisting = merged.any { existing ->
                    Rect.intersects(existing.bounds, rect) ||
                        existing.label.equals(clean, ignoreCase = true)
                }
                if (!overlapsExisting && rect.width() >= 18 && rect.height() >= 14) {
                    merged.add(
                        UiElementNode(
                            id = nextId++,
                            role = "OCR",
                            label = clean,
                            bounds = rect,
                            isPassword = false,
                            isClickable = true,
                            isEditable = false,
                            packageName = currentPackage
                        )
                    )
                }
            }
            merged
        } catch (_: Exception) {
            existingNodes
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    private suspend fun recognize(
        client: com.google.mlkit.vision.text.TextRecognizer,
        image: InputImage,
        sx: Float,
        sy: Float
    ): List<Pair<String, Rect>> = suspendCancellableCoroutine { cont ->
        client.process(image)
            .addOnSuccessListener { result ->
                val out = mutableListOf<Pair<String, Rect>>()
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        val b = line.boundingBox ?: continue
                        val scaled = Rect(
                            (b.left * sx).toInt(),
                            (b.top * sy).toInt(),
                            (b.right * sx).toInt(),
                            (b.bottom * sy).toInt()
                        )
                        out.add(line.text to scaled)
                    }
                }
                if (cont.isActive) cont.resume(out)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(emptyList())
            }
    }
}
