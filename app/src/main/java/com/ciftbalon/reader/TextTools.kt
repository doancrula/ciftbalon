package com.ciftbalon.reader

import android.content.Context
import android.graphics.Bitmap
import android.speech.tts.TextToSpeech
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

/** Telefonda çalışan yazı tanıma + İngilizce→Türkçe çeviri. */
object TextTools {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.TURKISH)
                .build()
        )
    }

    /** Balon resmindeki İngilizce metni okur. Sonuç ana iş parçacığında döner. */
    fun ocr(bmp: Bitmap, cb: (String?) -> Unit) {
        // Küçük yazılar için büyüt
        val img = if (bmp.width < 600) {
            val s = 600f / bmp.width
            Bitmap.createScaledBitmap(bmp, 600, (bmp.height * s).toInt().coerceAtLeast(1), true)
        } else bmp
        recognizer.process(InputImage.fromBitmap(img, 0))
            .addOnSuccessListener { cb(clean(it.text).ifBlank { null }) }
            .addOnFailureListener { cb(null) }
    }

    fun translate(text: String, cb: (result: String?, error: String?) -> Unit) {
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { cb(it, null) }
                    .addOnFailureListener { cb(null, "Çeviri yapılamadı") }
            }
            .addOnFailureListener {
                cb(null, "Çeviri modeli indirilemedi. İlk kullanımda internet gerekiyor (yaklaşık 30 MB, bir kez).")
            }
    }

    /**
     * Çizgi roman yazıları hep BÜYÜK HARF olur; okunması ve seslendirilmesi için
     * normal cümle düzenine çevirir, satır sonu tirelerini birleştirir.
     */
    fun clean(raw: String): String {
        var t = raw.replace(Regex("-\\s*\\n\\s*"), "").replace(Regex("\\s*\\n\\s*"), " ").trim()
        val letters = t.filter { it.isLetter() }
        if (letters.isNotEmpty() && letters.count { it.isUpperCase() } > letters.length * 0.7) {
            t = t.lowercase(Locale.US)
            val sb = StringBuilder(t)
            var capNext = true
            for (k in sb.indices) {
                val ch = sb[k]
                if (capNext && ch.isLetter()) { sb.setCharAt(k, ch.uppercaseChar()); capNext = false }
                if (ch == '.' || ch == '!' || ch == '?') capNext = true
            }
            t = sb.toString()
                .replace(Regex("\\bi\\b"), "I")
                .replace(Regex("\\bi'(m|ll|d|ve)\\b")) { "I'" + it.groupValues[1] }
        }
        return t.replace(Regex("\\s+"), " ")
    }
}

/** İngilizce sesli okuma (telefonun kendi metin okuma motoru). */
class Speaker(ctx: Context) {
    private var ready = false
    private var pending: String? = null
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            pending?.let { speakNow(it) }
            pending = null
        }
    }
    var rate = 0.9f

    init {
        tts.language = Locale.US
    }

    fun speak(text: String) {
        if (ready) speakNow(text) else pending = text
    }

    private fun speakNow(text: String) {
        tts.language = Locale.US
        tts.setSpeechRate(rate)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cb")
    }

    fun shutdown() = tts.shutdown()
}
