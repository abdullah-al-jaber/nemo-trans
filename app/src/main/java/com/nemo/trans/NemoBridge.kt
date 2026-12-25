package com.nemo.trans

import android.database.Cursor
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NemoBridge : ContentProvider() {
    companion object {
        const val SERVER = "localhost" // set to "localhost" or "mlkit"
        const val TAG = "NemoBridge"
        const val TIMEOUT = 6L
    }

    private val threadPool = Executors.newCachedThreadPool()
    private val mlKitTranslator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.CHINESE)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        ).also {
            Tasks.await(it.downloadModelIfNeeded(DownloadConditions.Builder().build()))
        }
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "translate" || arg == null) return null
        val bundle = Bundle()
        val result = when (SERVER) {
            "mlkit" -> fetchMlKit(arg)
            "localhost" -> fetchLocalHost(arg)
            else -> throw IllegalArgumentException("Unknown Server: $SERVER")
        }
        bundle.putString("result", result)
        return bundle
    }

    private fun fetchLocalHost(arg: String): String? {
        val future = threadPool.submit<String?> {
            val url = URL("http://localhost:8080/translate?text=${URLEncoder.encode(arg, "UTF-8")}")
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 3000
                conn.readTimeout = 5000
                if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        return try {
            future.get(TIMEOUT, TimeUnit.SECONDS)
        } catch (error: Exception) {
            Log.e(TAG, "Translation Failed: $arg", error)
            null
        }
    }

    private fun fetchMlKit(arg: String): String? {
        return try {
            Tasks.await(mlKitTranslator.translate(arg), TIMEOUT, TimeUnit.SECONDS)
        } catch (error: Exception) {
            Log.e(TAG, "Translation Failed: $arg", error)
            null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
    ): Int = 0

}