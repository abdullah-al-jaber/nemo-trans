package com.nemo.trans

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import androidx.core.net.toUri

object NemoTranslator {
    private const val TAG = "NemoTranslator"
    private val BRIDGE = "content://com.nemo.trans.bridge".toUri()

    private val threadPool = Executors.newFixedThreadPool(4)
    private val mainLooper = Handler(Looper.getMainLooper())
    private val cacheData = ConcurrentHashMap<String, String>()
    private val onResults = HashMap<String, MutableList<(String) -> Unit>>()

    fun translate(context: Context, text: String, onResult: (String) -> Unit): String {
        cacheData[text]?.let { return it }
        val shouldOnResult = synchronized(onResults) {
            (text !in onResults).also { onResults.getOrPut(text) { mutableListOf() }.add(onResult) }
        }
        if (shouldOnResult) threadPool.execute {
            val result = runCatching {
                context.contentResolver.call(BRIDGE, "translate", text, null)?.getString("result")
            }.onFailure { Log.e(TAG, "Request Failed: $text", it) }.getOrNull()
            val callbacks = synchronized(onResults) { onResults.remove(text).orEmpty() }
            if (!result.isNullOrBlank()) {
                cacheData[text] = result
                mainLooper.post { callbacks.forEach { it(result) } }
            }
        }
        return text
    }
}