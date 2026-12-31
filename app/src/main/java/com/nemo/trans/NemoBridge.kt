package com.nemo.trans

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "NemoBridge"
private const val SERVER = "localhost" // set to "localhost" or "mlkit"
private const val TIMEOUT = 6L
private const val ATTEMPT = 3

private interface Translator {
    fun translate(text: String): String?
}

private class MlKitTranslator : Translator {
    private val translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.CHINESE).setTargetLanguage(TranslateLanguage.ENGLISH).build()
        ).apply {
            Tasks.await(downloadModelIfNeeded(DownloadConditions.Builder().build()))
        }
    }

    override fun translate(text: String): String? = Tasks.await(translator.translate(text), TIMEOUT, TimeUnit.SECONDS)
}

private class LocalHostTranslator(private val executor: ExecutorService) : Translator {
    override fun translate(text: String): String? {
        val future = executor.submit<String?> {
            val url = URL("http://localhost:4122/translate?text=${URLEncoder.encode(text, "UTF-8")}")
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 3000
                conn.readTimeout = 5000
                if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { response -> response.readText() }
            } finally {
                conn.disconnect()
            }
        }
        return future.get(TIMEOUT, TimeUnit.SECONDS)
    }
}

class NemoBridge : ContentProvider() {
    private val ThreadPool = Executors.newCachedThreadPool()
    private val MlKitServer by lazy { MlKitTranslator() }
    private val LocalHostServer by lazy { LocalHostTranslator(ThreadPool) }

    private fun TranslatorServer(): Translator = when (SERVER) {
        "mlkit" -> MlKitServer
        "localhost" -> LocalHostServer
        else -> throw IllegalArgumentException("Unknown Translator Server: $SERVER")
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "translate" || arg == null) return null
        val result = (1..ATTEMPT).firstNotNullOfOrNull { attempt ->
            runCatching {
                TranslatorServer().translate(arg)?.trim()?.replaceFirstChar { it.uppercase() }
            }.onFailure { error ->
                Log.e(TAG, "Translation Failed [$SERVER] #$attempt: $arg", error)
            }.getOrNull()
        } ?: return null
        return Bundle().apply { putString("result", result) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
