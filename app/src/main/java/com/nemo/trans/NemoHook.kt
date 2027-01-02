package com.nemo.trans

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.ref.WeakReference
import kotlin.math.max

private const val TAG = "NemoHook"
private const val MIN_FONT_SP = 12f

class NemoHook : XposedModule() {
    private var ApplicationContext: Context? = null
    private var CurrentActivity: WeakReference<Activity>? = null
    private val _ViewStack = ThreadLocal.withInitial { ArrayDeque<View>() }
    private val _StaticLayoutBuilding = ThreadLocal.withInitial { false }

    private fun MinFontSize(context: Context): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, MIN_FONT_SP, context.resources.displayMetrics)

    private fun FitPaint(OriginalPaint: Paint, OriginalText: String, ResultText: String, MinSize: Float = MinFontSize(ApplicationContext!!)): Paint {
        val ResultPaint = Paint(OriginalPaint)
        val OriginalWidth = OriginalPaint.measureText(OriginalText)
        while (ResultPaint.measureText(ResultText) > OriginalWidth && ResultPaint.textSize > MinSize) {
            ResultPaint.textSize = maxOf(MinSize, ResultPaint.textSize * 0.9f)
        }
        return ResultPaint
    }

    private fun StaticLayoutBuilder(text: CharSequence, paint: TextPaint, width: Int): StaticLayout {
        _StaticLayoutBuilding.set(true)
        return runCatching {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width).build()
        }.also { _StaticLayoutBuilding.set(false) }.getOrThrow()
    }

    private fun MapOffset(Original: String, Result: String, Start: Int, End: Int, OriginalPaint: Paint, ResultPaint: Paint, ClipWidth: Float): Pair<Int, Int> {
        val OriginalWidth = OriginalPaint.measureText(Original)
        if (OriginalWidth <= 0f) return 0 to Result.length
        val Scale = maxOf(OriginalWidth, ClipWidth) / OriginalWidth
        fun CutFor(Offset: Int): Int {
            if (Offset <= 0) return 0
            if (Offset >= Original.length) return Result.length
            val Target = OriginalPaint.measureText(Original, 0, Offset) * Scale
            val Fit = ResultPaint.breakText(Result, 0, Result.length, true, Target, null)
            if (Fit == Result.length || ' ' !in Result) return Fit
            val Before = Result.lastIndexOf(' ', Fit - 1) + 1
            val After = Result.indexOf(' ', Fit).let { if (it < 0) Result.length else it + 1 }
            return if (Fit - Before <= After - Fit) Before else After
        }
        return CutFor(Start) to CutFor(End)
    }

    @SuppressLint("PrivateApi")
    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage || param.packageName == "com.nemo.trans") return
        log(Log.INFO, TAG, "Package Hooked: ${param.packageName}")

        Application::class.java.getDeclaredMethod("onCreate").let { method ->
            hook(method).intercept { chain ->
                ApplicationContext = (chain.thisObject as Application).applicationContext
                chain.proceed()
            }
        }

        Activity::class.java.getDeclaredMethod("onResume").let { method ->
            hook(method).intercept { chain ->
                CurrentActivity = WeakReference(chain.thisObject as Activity)
                chain.proceed()
            }
        }

        val TextViewMethods = listOf(
            TextView::class.java.getDeclaredMethod("setText", CharSequence::class.java, TextView.BufferType::class.java),
            TextView::class.java.getDeclaredMethod("setHint", CharSequence::class.java),
        )
        TextViewMethods.forEach { method ->
            hook(method).intercept { chain ->
                val context = ApplicationContext ?: return@intercept chain.proceed()
                val text = (chain.getArg(0) as? CharSequence)?.toString()
                if (text.isNullOrBlank()) return@intercept chain.proceed()
                val view = chain.thisObject as TextView
                val args = chain.args.toTypedArray()
                val result = NemoTranslator.TranslateAsync(context, text) { result ->
                    view.post {
                        try {
                            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, FitPaint(view.paint, text, result, MinFontSize(view.context) * 1.25F).textSize)
                            if (view.text?.toString() == text && method.name == "setText") view.text = result
                            if (view.hint?.toString() == text && method.name == "setHint") view.hint = result
                        } catch (error: Throwable) {
                            Log.e(TAG, "TextView Update Failed [$text] :", error)
                        }
                    }
                } ?: return@intercept chain.proceed()
                if (result == text) return@intercept chain.proceed()
                args[0] = result
                chain.proceed(args)
            }
        }

        listOf(
            View::class.java.getDeclaredMethod("measure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
            View::class.java.getDeclaredMethod("layout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
            View::class.java.getDeclaredMethod("draw", Canvas::class.java),
            ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java),
        ).forEach { method ->
            hook(method).intercept { chain ->
                _ViewStack.get()?.addLast(chain.thisObject as View)
                runCatching { chain.proceed() }.also { _ViewStack.get()?.removeLastOrNull() }.getOrThrow()

            }
        }
        StaticLayout.Builder::class.java.getDeclaredMethod(
            "obtain",
            CharSequence::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            TextPaint::class.java,
            Int::class.javaPrimitiveType,
        ).let { method ->
            hook(method).intercept { chain ->
                if (_StaticLayoutBuilding.get() == true) return@intercept chain.proceed()
                val context = ApplicationContext ?: return@intercept chain.proceed()
                val OwnerView = _ViewStack.get()?.lastOrNull()
                if (OwnerView is TextView) return@intercept chain.proceed()
                val text = (chain.getArg(0) as? CharSequence)?.toString()
                if (text.isNullOrBlank()) return@intercept chain.proceed()
                if (chain.getArg(1) != 0 || chain.getArg(2) != text.length) return@intercept chain.proceed()
                val result = NemoTranslator.TranslateAsync(context, text) {
                    try {
                        OwnerView!!.requestLayout()
                    } catch (error: Throwable) {
                        Log.e(TAG, "StaticLayout Update Failed [$text] :", error)
                    }
                } ?: return@intercept chain.proceed()
                if (result == text) return@intercept chain.proceed()
                val paint = chain.getArg(3) as TextPaint
                val width = chain.getArg(4) as Int
                val TargetHeight = StaticLayoutBuilder(text, paint, width).height
                val MinSize = MinFontSize(context)
                val _FitPaint = TextPaint(paint)
                while (_FitPaint.textSize > MinSize && StaticLayoutBuilder(result, _FitPaint, width).height > TargetHeight) {
                    _FitPaint.textSize = max(_FitPaint.textSize * 0.9f, MinSize)
                }
                val args = chain.args.toTypedArray()
                args[0] = result
                args[1] = 0
                args[2] = result.length
                args[3] = _FitPaint
                chain.proceed(args)
            }
        }

        val ToastMethods = listOf(
            Toast::class.java.getDeclaredMethod(
                "makeText",
                Context::class.java,
                CharSequence::class.java,
                Int::class.javaPrimitiveType,
            ),
            Toast::class.java.getDeclaredMethod("setText", CharSequence::class.java),
        )
        ToastMethods.forEach { method ->
            hook(method).intercept { chain ->
                val context = ApplicationContext ?: return@intercept chain.proceed()
                val idx = chain.args.indexOfFirst { arg -> arg is CharSequence }
                val text = (chain.getArg(idx) as? CharSequence)?.toString()
                if (text.isNullOrBlank()) return@intercept chain.proceed()
                val args = chain.args.toTypedArray()
                val result = NemoTranslator.TranslateSync(context, text) ?: return@intercept chain.proceed()
                args[idx] = result
                Log.d(TAG, "Toast: $text -> $result")
                chain.proceed(args)
            }
        }

        val CanvasClassMethods = listOfNotNull(
            Canvas::class.java,
            runCatching { Class.forName("android.graphics.BaseRecordingCanvas") }.getOrNull(),
        ).flatMap { CanvasClass ->
            CanvasClass.declaredMethods.filter { it.name == "drawText" || it.name == "drawTextRun" }.filter { it.parameterCount > 0 }.filter {
                it.parameterTypes[0] in arrayOf(
                    String::class.java, CharSequence::class.java, CharArray::class.java
                )
            }
        }
        CanvasClassMethods.forEach { method ->
            hook(method).intercept { chain ->
                val context = ApplicationContext ?: return@intercept chain.proceed()
                val RawArg = chain.getArg(0) ?: return@intercept chain.proceed()
                val text = if (RawArg is CharArray) String(RawArg) else RawArg.toString()
                if (text.isBlank()) return@intercept chain.proceed()
                val args = chain.args.toTypedArray()
                val result = NemoTranslator.TranslateAsync(context, text) {
                    try {
                        CurrentActivity!!.get()!!.let { activity -> activity.runOnUiThread { activity.window.decorView.invalidate() } }
                    } catch (error: Throwable) {
                        Log.e(TAG, "Canvas Update Failed [$text] :", error)
                    }
                } ?: return@intercept chain.proceed()
                if (result == text) return@intercept chain.proceed()
                val _CharArray = RawArg is CharArray
                val OriginalPaint = chain.args.last() as Paint
                val ResultPaint = FitPaint(OriginalPaint, text, result)
                val ClipWidth = (chain.thisObject as Canvas).clipBounds.width().toFloat()
                args[0] = if (_CharArray) result.toCharArray() else result
                args[args.lastIndex] = ResultPaint
                val MapOffsets = when (method.parameterCount) {
                    6, 9 -> {
                        val OriginalStart = args[1] as Int
                        val OriginalEnd = if (_CharArray) OriginalStart + (args[2] as Int) else args[2] as Int
                        MapOffset(text, result, OriginalStart, OriginalEnd, OriginalPaint, ResultPaint, ClipWidth)
                    }

                    else -> null
                }
                MapOffsets?.let { (ResultStart, ResultEnd) ->
                    args[1] = ResultStart
                    args[2] = if (_CharArray) ResultEnd - ResultStart else ResultEnd
                }
                if (method.parameterCount == 9) {
                    args[3] = 0
                    args[4] = result.length
                }
                chain.proceed(args)
            }
        }
    }
}
