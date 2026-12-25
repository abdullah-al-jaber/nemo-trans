package com.nemo.trans

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import androidx.core.net.toUri

object NemoTranslator {

    private val threadPool = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cacheData = ConcurrentHashMap<String, String>()
    private val currentKeys = ConcurrentHashMap.newKeySet<String>()
    private val completeData = ConcurrentHashMap.newKeySet<String>()

    fun translateAsync(context: Context, text: String, onResult: (String) -> Unit): String {
        if (completeData.contains((text))) return text
        cacheData[text]?.let {
            mainHandler.post { onResult(it) }
            return it
        }
        if (currentKeys.add(text)) {
            threadPool.execute {
                val result = try {
                    context.contentResolver.call(
                        "content://com.nemo.trans.bridge".toUri(), "translate", text, null
                    )?.getString("result")
                } catch (error: Exception) {
                    Log.e("NemoTranslator", "Request Async Failed: $text", error)
                    null
                }
                currentKeys.remove(text)
                if (result.isNullOrBlank()) return@execute
                cacheData[text] = result
                completeData.add(result)
                mainHandler.post { onResult(result) }
            }
        }
        return text
    }

    fun translateSync(context: Context, text: String): String {
        if (completeData.contains(text)) return text
        cacheData[text]?.let { return it }
        return try {
            val result = context.contentResolver.call(
                "content://com.nemo.trans.bridge".toUri(), "translate", text, null
            )?.getString("result")
            if (result.isNullOrBlank()) return text
            cacheData[text] = result
            completeData.add(result)
            Log.d("NemoTranslator", "Request Sync Success: $text -> $result")
            result
        } catch (error: Exception) {
            Log.e("NemoTranslator", "Request Sync Failed: $text", error)
            text
        }
    }

}