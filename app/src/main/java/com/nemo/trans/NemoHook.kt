package com.nemo.trans

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class NemoHook : XposedModule() {

    private var appCtx: Context? = null
    private val minFntSize = 1.5f

    private fun fitPnt(paint: Paint, original: String, translated: String, dpi: Float): Paint {
        val originalWidth = paint.measureText(original)
        val translatedWidth = paint.measureText(translated)
        if (originalWidth <= 0f || translatedWidth <= originalWidth) return paint
        val minPx = minFntSize * dpi / 25.4f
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
        paint: Paint,
        original: String,
        translated: String,
        start: Int,
        end: Int
    ): String {
        val startIndex = widthBoundary(paint, original, translated, start)
        val endIndex = widthBoundary(paint, original, translated, end)
        if (endIndex <= startIndex) return ""

        val suffix = if (isMidWord(translated, endIndex)) "-" else ""
        return translated.substring(startIndex, endIndex).trim() + suffix
    }

    @SuppressLint("PrivateApi")
    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage) {
            Log.i("NemoHook", "Hooked: ${param.packageName}")

            Application::class.java.getDeclaredMethod("onCreate").let { method ->
                hook(method).intercept { chain ->
                    val app = chain.thisObject as Application
                    appCtx = app.applicationContext
                    chain.proceed()
                }
            }

            TextView::class.java.declaredMethods.filter { it.name == "setText" || it.name == "setHint" }
                .filter { it.parameterTypes.contentEquals(arrayOf(CharSequence::class.java)) }
                .forEach { method ->
                    hook(method).intercept { chain ->
                        val idx = 0
                        val context = appCtx ?: return@intercept chain.proceed()
                        val view = chain.thisObject as TextView
                        val text = (chain.getArg(idx) as? CharSequence)?.toString()
                        if (text.isNullOrBlank()) return@intercept chain.proceed()
                        if (method.name == "setText" && view.keyListener != null) return@intercept chain.proceed()
                        val args = chain.args.toTypedArray()
                        args[idx] = NemoTranslator.translateAsync(context, text) { result ->
                            if (method.name == "setText") {
                                if (view.hint?.toString() == text) view.text = result
                            } else {
                                if (view.text?.toString() == text) view.hint = result
                            }
                        }
                        chain.proceed(args)
                    }
                }

            Toast::class.java.declaredMethods.filter { it.name == "setText" }
                .filter { it.parameterTypes.contentEquals(arrayOf(CharSequence::class.java)) }
                .forEach { method ->
                    hook(method).intercept { chain ->
                        val idx = 0
                        val context = appCtx ?: return@intercept chain.proceed()
                        val text = (chain.getArg(idx) as? CharSequence)?.toString()
                        if (text.isNullOrBlank()) return@intercept chain.proceed()
                        val args = chain.args.toTypedArray()
                        args[idx] = NemoTranslator.translateSync(context, text)
                        chain.proceed(args)
                    }
                }

            val baseRecordingCanvas = try {
                Class.forName("android.graphics.BaseRecordingCanvas")
            } catch (error: Throwable) {
                Log.e("NemoHook", "Hook BaseRecordingCanvas Failed", error)
                null
            }
            listOfNotNull(Canvas::class.java, baseRecordingCanvas).forEach { canvasClass ->
                canvasClass.declaredMethods.filter { it.name == "drawText" || it.name == "drawTextRun" }
                    .filter { it.parameterCount > 0 }.filter {
                        it.parameterTypes[0] in arrayOf(
                            String::class.java, CharSequence::class.java, CharArray::class.java
                        )
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val context = appCtx ?: return@intercept chain.proceed()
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
                            val result = NemoTranslator.translateAsync(context, text) {}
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
    }

}

