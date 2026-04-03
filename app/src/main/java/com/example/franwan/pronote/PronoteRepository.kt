package com.example.franwan.pronote

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Repository Pronote — gère les appels au serveur Flask FranWan.
 * Deux méthodes : qrcode (première connexion) et token (reconnexions suivantes).
 */
class PronoteRepository(private val context: Context) {

    companion object {
        private const val PREFS_NAME   = "PronotePrefs"
        private const val KEY_CREDS    = "pronote_credentials"
        private const val SERVER_URL   = "https://franwan.alwaysdata.net/pronote"
        private const val TIMEOUT_SECS = 60L
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    private val http = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECS, TimeUnit.SECONDS)
        .build()

    // ── Modèles ──────────────────────────────────────────────────────────────

    data class PronoteCourse(
        val day: String,
        val date: String,
        val time: String,
        val time_end: String?,
        val course: String,
        val room: String,
        val teacher: String?,
        val memo: String?
    )

    sealed class PronoteResult<out T> {
        data class Success<T>(val data: T, val credentials: Map<String, Any>?) : PronoteResult<T>()
        data class Error(val message: String, val hint: String? = null) : PronoteResult<Nothing>()
    }

    // ── Credentials persistants ───────────────────────────────────────────────

    fun saveCredentials(credentials: Map<String, Any>) {
        prefs.edit().putString(KEY_CREDS, gson.toJson(credentials)).apply()
    }

    fun loadCredentials(): Map<String, Any>? {
        val json = prefs.getString(KEY_CREDS, null) ?: return null
        return try {
            val type = object : TypeToken<Map<String, Any>>() {}.type
            gson.fromJson(json, type)
        } catch (e: Exception) { null }
    }

    fun clearCredentials() {
        prefs.edit().remove(KEY_CREDS).apply()
    }

    fun hasSavedCredentials(): Boolean = prefs.contains(KEY_CREDS)

    // ── API calls ─────────────────────────────────────────────────────────────

    /**
     * Connexion par QR code (première utilisation).
     * @param qrData  contenu JSON du QR code Pronote (Map déjà parsée)
     * @param pin     code PIN à 4 chiffres
     * @param weekOffset 0 = semaine courante, 1 = semaine suivante
     */
    suspend fun loginWithQrCode(
        qrData: Map<String, Any>,
        pin: String,
        weekOffset: Int = 0
    ): PronoteResult<List<PronoteCourse>> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("method", "qrcode")
            put("qr_data", JSONObject(qrData))
            put("pin", pin)
            put("week_offset", weekOffset)
        }
        call(body)
    }

    /**
     * Reconnexion par token sauvegardé.
     * @param weekOffset 0 = semaine courante, 1 = semaine suivante
     */
    suspend fun loginWithToken(weekOffset: Int = 0): PronoteResult<List<PronoteCourse>> =
        withContext(Dispatchers.IO) {
            val creds = loadCredentials()
                ?: return@withContext PronoteResult.Error("Aucun token sauvegardé.", "Reconnecte-toi via QR code.")
            val body = JSONObject().apply {
                put("method", "token")
                put("credentials", JSONObject(creds))
                put("week_offset", weekOffset)
            }
            call(body)
        }

    // ── Logique commune ───────────────────────────────────────────────────────

    @Suppress("UNCHECKED_CAST")
    private fun call(body: JSONObject): PronoteResult<List<PronoteCourse>> {
        return try {
            val request = Request.Builder()
                .url("$SERVER_URL/timetable")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val response = http.newCall(request).execute()
            val responseBody = response.body?.string() ?: return PronoteResult.Error("Réponse vide du serveur.")
            val json = JSONObject(responseBody)

            if (json.optBoolean("success", false)) {
                val coursesArray = json.getJSONArray("courses")
                val courses = (0 until coursesArray.length()).map { i ->
                    val c = coursesArray.getJSONObject(i)
                    PronoteCourse(
                        day      = c.optString("day"),
                        date     = c.optString("date"),
                        time     = c.optString("time"),
                        time_end = c.optString("time_end").takeIf { it.isNotEmpty() },
                        course   = c.optString("course"),
                        room     = c.optString("room"),
                        teacher  = c.optString("teacher").takeIf { it.isNotEmpty() },
                        memo     = c.optString("memo").takeIf { it.isNotEmpty() }
                    )
                }

                // Mettre à jour les credentials si le serveur en renvoie de nouveaux
                val newCreds = json.optJSONObject("credentials")
                val credsMap: Map<String, Any>? = if (newCreds != null) {
                    val type = object : TypeToken<Map<String, Any>>() {}.type
                    gson.fromJson(newCreds.toString(), type)
                } else null

                if (credsMap != null) saveCredentials(credsMap)

                PronoteResult.Success(courses, credsMap)
            } else {
                PronoteResult.Error(
                    message = json.optString("error", "Erreur inconnue"),
                    hint    = json.optString("hint").takeIf { it.isNotEmpty() }
                )
            }
        } catch (e: Exception) {
            PronoteResult.Error("Erreur réseau : ${e.message}")
        }
    }
}