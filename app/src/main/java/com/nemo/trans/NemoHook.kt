package com.nemo.trans

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.widget.TextView
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class NemoHook : XposedModule() {
    companion object {
        const val TAG = "NemoHook"
        const val MIN_FONT_MM = 1.5f
    }

    private var applicationContext: Context? = null
    private val bypassedTextView = HashSet<TextView>()

    private fun bypassTextView(textView: TextView, bypassFunc: () -> Unit) {
        bypassedTextView += textView
        runCatching(bypassFunc).onFailure { error -> Log.e(TAG, "Bypass TextView Failed", error) }
        bypassedTextView -= textView
    }

    private fun fitPnt(paint: Paint, original: String, translated: String, dpi: Float): Paint {
        val originalWidth = paint.measureText(original)
        val translatedWidth = paint.measureText(translated)
        if (originalWidth <= 0f || translatedWidth <= originalWidth) return paint
        val minPx = MIN_FONT_MM * dpi / 25.4f
        val fitSize = paint.textSize * (originalWidth / translatedWidth)
        val target = min(max(fitSize, minPx), paint.textSize)
        return Paint(paint).apply {
            textSize = target
        }
    }

    private fun isLatinLetter(char: Char): Boolean =
        char.isLetterOrDigit() && Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN

    private fun isMidWord(text: String, idx: Int): Boolean {
        return !(idx <= 0 || idx >= text.length) && isLatinLetter(text[idx - 1]) && isLatinLetter(
            text[idx]
        )
    }

    private fun widthBoundary(paint: Paint, original: String, translated: String, pos: Int): Int {
        val total = paint.measureText(original)
        if (total <= 0f || translated.isEmpty()) return 0
        val frac = paint.measureText(original, 0, pos) / total
        return (frac * translated.length).roundToInt().coerceIn(0, translated.length)
    }

    private fun percentSlice(
        paint: Paint, original: String, translated: String, start: Int, end: Int
    ): String {
        val startIndex = widthBoundary(paint, original, translated, start)
        val endIndex = widthBoundary(paint, original, translated, end)
        if (endIndex <= startIndex) return ""

        val suffix = if (isMidWord(translated, endIndex)) "-" else ""
        return translated.substring(startIndex, endIndex).trim() + suffix
    }

    @SuppressLint("PrivateApi")
    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return Unit
        Log.i(TAG, "Hooked: ${param.packageName}")

        Application::class.java.getDeclaredMethod("onCreate").let { method ->
            hook(method).intercept { chain ->
                applicationContext = (chain.thisObject as Application).applicationContext
                chain.proceed()
            }
        }

        val textViewMethods = listOf(
            TextView::class.java.getDeclaredMethod(
                "setText", CharSequence::class.java, TextView.BufferType::class.java
            ), TextView::class.java.getDeclaredMethod(
                "setHint", CharSequence::class.java
            )
        )
        textViewMethods.forEach { method ->
            hook(method).intercept { chain ->
                val context = applicationContext ?: return@intercept chain.proceed()
                val view = chain.thisObject as TextView
                if (view in bypassedTextView) return@intercept chain.proceed()
                val text = (chain.getArg(0) as? CharSequence)?.toString()
                if (text.isNullOrBlank()) return@intercept chain.proceed()
                if ((chain.args.getOrNull(1) as? TextView.BufferType) == TextView.BufferType.EDITABLE || view.keyListener != null) return@intercept chain.proceed()
                val args = chain.args.toTypedArray()
                args[0] = NemoTranslator.translate(context, text) { result ->
                    if (result == text) return@translate
                    bypassTextView(view) {
                        if (view.text?.toString() == text) view.text = result
                        if (view.hint?.toString() == text) view.hint = result
                    }
                }
                chain.proceed(args)
            }
        }

        val canvasClassMethods = listOfNotNull(
            Canvas::class.java,
            runCatching { Class.forName("android.graphics.BaseRecordingCanvas") }.getOrNull()
        ).flatMap { canvasClass ->
            canvasClass.declaredMethods
                .filter { it.name == "drawText" || it.name == "drawTextRun" }
                .filter { it.parameterCount > 0 }
                .filter {
                    it.parameterTypes[0] in arrayOf(
                        String::class.java,
                        CharSequence::class.java,
                        CharArray::class.java
                    )
                }
        }
        canvasClassMethods.forEach { method ->
            hook(method).intercept { chain ->
                val context = applicationContext ?: return@intercept chain.proceed()
                val raw = chain.getArg(0) ?: return@intercept chain.proceed()
                val text = if (raw is CharArray) String(raw) else raw.toString()
                if (text.isBlank()) return@intercept chain.proceed()
                val (start, end) = when (method.parameterCount) {
                    4 -> 0 to text.length
                    6, 9 -> {
                        val a = (chain.getArg(1) as Number).toInt()
                        val b = (chain.getArg(2) as Number).toInt()
                        if (raw is CharArray) a to a + b else a to b
                    }

                    else -> return@intercept chain.proceed()
                }
                if (start < 0 || end > text.length || start >= end) return@intercept chain.proceed()
                val result = NemoTranslator.translate(context, text) {}
                if (result == text) return@intercept chain.proceed()
                val args = chain.args.toTypedArray()
                val slice = percentSlice(
                    args[args.indexOfLast { it is Paint }] as Paint,
                    text,
                    result,
                    start,
                    end
                )
                if (slice.isBlank()) return@intercept chain.proceed()
                args[0] = if (raw is CharArray) slice.toCharArray() else slice
                when (method.parameterCount) {
                    6 -> {
                        args[1] = 0; args[2] = slice.length
                    }

                    9 -> {
                        args[1] = 0; args[2] = slice.length; args[3] = 0; args[4] =
                            slice.length
                    }
                }
                val pntIdx = args.indexOfLast { it is Paint }
                if (pntIdx >= 0) {
                    val srcPnt = args[pntIdx] as Paint
                    val fitPnt = fitPnt(
                        srcPnt,
                        text.substring(start, end),
                        slice,
                        context.resources.displayMetrics.xdpi
                    )
                    val xIdx = when (method.parameterCount) {
                        4 -> 1; 6 -> 3; 9 -> 5; else -> -1
                    }
                    if (xIdx >= 0) {
                        val yIdx = xIdx + 1
                        val y = (args[yIdx] as Number).toFloat()
                        val srcFm = srcPnt.fontMetrics
                        val fitFm = fitPnt.fontMetrics
                        val origMidY = y + (srcFm.ascent + srcFm.descent) / 2f
                        args[yIdx] = origMidY - (fitFm.ascent + fitFm.descent) / 2f
                    }
                    args[pntIdx] = fitPnt
                }
                chain.proceed(args)
            }
        }
    }

}

