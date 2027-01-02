package com.nemo.trans

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.net.toUri
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "NemoTranslator"
private val BRIDGE = "content://com.nemo.trans.bridge".toUri()

object NemoTranslator {
    private val ThreadPool = Executors.newFixedThreadPool(4)
    private val MainHandler = Handler(Looper.getMainLooper())
    private val cache = ConcurrentHashMap<String, String>()
    private val memory = ConcurrentHashMap.newKeySet<String>()
    private val callbacks = HashMap<String, MutableList<(String) -> Unit>>()

    fun TranslateAsync(context: Context, text: String, callback: (String) -> Unit): String? {
        if (!text.any { it.isLetter() }) return text
        kotlin.synchronized(callbacks) {
            if (text in memory) return null
            if (text !in callbacks) cache[text]?.let { result -> return result }
            val PrimeCallback = (text !in callbacks).also { callbacks.getOrPut(text) { mutableListOf() }.add(callback) }
            if (PrimeCallback) ThreadPool.execute {
                val result = runCatching {
                    context.contentResolver.call(BRIDGE, "translate", text, null)?.getString("result")
                }.onFailure { error -> Log.e(TAG, "Request Async Failed: $text", error) }.getOrNull()?.ifBlank { null }
                MainHandler.post {
                    val callbacks = kotlin.synchronized(callbacks) {
                        result?.let { result ->
                            cache[text] = result
                            memory += result
                        }
                        callbacks.remove(text).orEmpty()
                    }
                    if (result != null) callbacks.forEach { callback -> callback(result) }
                }
            }
        }
        return text
    }

    fun TranslateSync(context: Context, text: String, timeout: Long = 6L): String? {
        if (!text.any { it.isLetter() }) return text
        val future = CompletableFuture<String>()
        val result = TranslateAsync(context, text) { result -> future.complete(result) } ?: return null
        if (result != text) return result
        return runCatching {
            future.get(timeout, TimeUnit.SECONDS)
        }.onFailure { error -> Log.e(TAG, "Request Sync Failed: $text", error) }.getOrDefault(text)
    }
}
