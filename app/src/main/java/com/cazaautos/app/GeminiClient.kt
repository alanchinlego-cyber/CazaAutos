package com.cazaautos.app

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Le manda el recorte de UN auto a Gemini y recibe marca, modelo, años y precio en pesos.
 * Solo se llama una vez por auto nuevo, con un límite de solicitudes por minuto.
 */
class GeminiClient(private val prefs: SharedPreferences) {

    sealed class Result {
        data class Car(val info: CarInfo) : Result()
        object NotCar : Result()
        data class Error(val message: String, val retryLater: Boolean) : Result()
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val inFlight = AtomicInteger(0)
    @Volatile private var lastStart = 0L
    @Volatile private var pausedUntil = 0L
    @Volatile var lastError: String? = null
        private set

    val apiKey: String get() = prefs.getString(KEY_API, "")!!.trim()
    val model: String get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL)!!.trim().ifEmpty { DEFAULT_MODEL }
    private val requestsPerMinute: Int get() = prefs.getInt(KEY_RPM, 12).coerceIn(1, 120)

    /** ¿Se puede mandar otra solicitud ahora mismo? */
    fun canSend(now: Long): Boolean {
        if (apiKey.isEmpty()) return false
        if (now < pausedUntil) return false
        if (inFlight.get() >= 2) return false
        return now - lastStart >= 60_000L / requestsPerMinute
    }

    fun identify(crop: Bitmap, onResult: (Result) -> Unit) {
        lastStart = System.currentTimeMillis()
        inFlight.incrementAndGet()
        val jpeg = ByteArrayOutputStream().use {
            crop.compress(Bitmap.CompressFormat.JPEG, 85, it); it.toByteArray()
        }
        send(model, jpeg, triedFallback = false) { r ->
            inFlight.decrementAndGet()
            onResult(r)
        }
    }

    private fun send(modelId: String, jpeg: ByteArray, triedFallback: Boolean, done: (Result) -> Unit) {
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray()
                    .put(JSONObject().put("text", PROMPT))
                    .put(JSONObject().put("inline_data", JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))))
            }))
            put("generationConfig", JSONObject()
                .put("temperature", 0.2)
                .put("responseMimeType", "application/json"))
        }
        val req = Request.Builder()
            .url("$BASE/models/$modelId:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                lastError = "Sin conexión"
                done(Result.Error("Sin conexión", retryLater = true))
            }

            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string().orEmpty()
                val code = response.code
                response.close()
                when {
                    code == 200 -> done(parse(text))
                    code == 404 && !triedFallback -> {
                        // El modelo ya no existe: busco otro "flash" disponible y lo guardo.
                        val alt = findFlashModel()
                        if (alt != null && alt != modelId) {
                            prefs.edit().putString(KEY_MODEL, alt).apply()
                            send(alt, jpeg, triedFallback = true, done)
                        } else {
                            lastError = "Modelo no encontrado: $modelId"
                            done(Result.Error(lastError!!, retryLater = false))
                        }
                    }
                    code == 429 -> {
                        pausedUntil = System.currentTimeMillis() + 30_000
                        lastError = "Límite gratis alcanzado, espero 30 s"
                        done(Result.Error(lastError!!, retryLater = true))
                    }
                    code == 400 || code == 401 || code == 403 -> {
                        lastError = if (text.contains("API_KEY", true) || code != 400) "Clave de API inválida" else "Error $code"
                        Log.w(TAG, text.take(500))
                        done(Result.Error(lastError!!, retryLater = false))
                    }
                    else -> {
                        pausedUntil = System.currentTimeMillis() + 5_000
                        lastError = "Error del servidor ($code)"
                        done(Result.Error(lastError!!, retryLater = true))
                    }
                }
            }
        })
    }

    private fun parse(raw: String): Result = try {
        val parts = JSONObject(raw).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
        }
        val s = sb.toString()
        val json = JSONObject(s.substring(s.indexOf('{'), s.lastIndexOf('}') + 1))
        lastError = null
        if (!json.optBoolean("es_vehiculo", true) || json.optString("modelo").isBlank()) {
            Result.NotCar
        } else {
            val min = json.optLong("precio_min_mxn", 0)
            val maxP = max(min, json.optLong("precio_max_mxn", min))
            Result.Car(CarInfo(
                brand = json.optString("marca").trim(),
                model = json.optString("modelo").trim(),
                years = json.optString("anios").trim(),
                priceMin = min,
                priceMax = maxP,
                confidence = json.optString("confianza", "media"),
                rarity = json.optString("rareza", "comun").lowercase().replace(" ", "_").replace("ú", "u").replace("ó", "o"),
                note = json.optString("nota").trim().take(30),
            ))
        }
    } catch (e: Exception) {
        Log.w(TAG, "No pude leer la respuesta: ${raw.take(300)}", e)
        Result.Error("Respuesta rara", retryLater = true)
    }

    /** Pide la lista de modelos de la cuenta y elige uno "flash" (de preferencia "flash-lite"). */
    private fun findFlashModel(): String? = try {
        val req = Request.Builder().url("$BASE/models?pageSize=200")
            .header("x-goog-api-key", apiKey).build()
        http.newCall(req).execute().use { resp ->
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models") ?: JSONArray()
            val names = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { m ->
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    methods.contains("generateContent")
                }
                .map { it.optString("name").removePrefix("models/") }
                .filter { n -> n.contains("flash") && listOf("image", "tts", "live", "audio", "embed", "thinking").none { n.contains(it) } }
            names.firstOrNull { it.contains("lite") && it.contains("latest") }
                ?: names.firstOrNull { it.contains("latest") }
                ?: names.firstOrNull { it.contains("lite") && !it.contains("preview") }
                ?: names.firstOrNull { !it.contains("preview") }
                ?: names.firstOrNull()
        }
    } catch (e: Exception) { null }

    companion object {
        private const val TAG = "Gemini"
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_MODEL = "gemini-flash-lite-latest"
        const val KEY_API = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_RPM = "rpm"

        private val PROMPT = """
            Eres experto en autos del mercado mexicano. La imagen es un recorte de un video de la calle grabado en México.
            Identifica el vehículo principal de la imagen (el más grande y centrado).
            Responde SOLO con este JSON, sin texto extra:
            {"es_vehiculo": true, "marca": "Nissan", "modelo": "Versa", "anios": "2020-2023", "precio_min_mxn": 210000, "precio_max_mxn": 260000, "confianza": "alta", "rareza": "comun", "nota": ""}
            Reglas:
            - "anios": la generación o rango de años que mejor coincide con lo que ves.
            - Los precios son el valor aproximado de venta de ese auto USADO en México hoy, en pesos mexicanos, para esos años.
            - "confianza": "alta", "media" o "baja". Si la imagen está borrosa, da tu mejor estimación con confianza "baja".
            - "rareza": qué tan difícil es ver ese auto en las calles de México hoy:
              "comun" (se ve a diario, ej. Versa, Aveo, Jetta), "poco_comun" (se ve de vez en cuando),
              "raro" (casi no se ve: deportivos, importados poco vendidos, ediciones especiales) o
              "coleccion" (clásicos, autos de colección, ediciones limitadas, superdeportivos).
            - "nota": si es "raro" o "coleccion", máximo 4 palabras de por qué (ej. "Edición limitada", "Clásico de los 70"). Si no, "".
            - Si no hay ningún vehículo, responde {"es_vehiculo": false}.
        """.trimIndent()
    }
}
