package com.example.franwan.pronote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.franwan.ClassItem
import com.example.franwan.R
import com.google.gson.Gson
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

/**
 * Activité d'import Pronote.
 *
 * Deux modes :
 *  - Scanner QR code avec la caméra (ML Kit)
 *  - Reconnexion automatique si des credentials sont déjà sauvegardés
 *
 * Retourne vers MainActivity avec les extras :
 *   EXTRA_WEEK1_COURSES  : String JSON (List<ClassItem>) pour la semaine 1
 *   EXTRA_WEEK2_COURSES  : String JSON (List<ClassItem>) pour la semaine 2
 *   EXTRA_IMPORT_SUCCESS : Boolean
 */
class PronoteImportActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_WEEK1_COURSES  = "pronote_week1_courses"
        const val EXTRA_WEEK2_COURSES  = "pronote_week2_courses"
        const val EXTRA_IMPORT_SUCCESS = "pronote_import_success"
        private const val TAG = "PronoteImport"
    }

    private lateinit var repo: PronoteRepository
    private val gson = Gson()

    // Vues
    private lateinit var statusText: TextView
    private lateinit var statusIcon: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var scanQrButton: Button
    private lateinit var reconnectButton: Button
    private lateinit var clearCredsButton: Button
    private lateinit var weekGroup: RadioGroup
    private lateinit var radioWeek1: RadioButton
    private lateinit var radioWeek2: RadioButton
    private lateinit var infoText: TextView
    private lateinit var pinLayout: LinearLayout
    private lateinit var pinInput: EditText
    private lateinit var confirmPinButton: Button

    // État QR code en attente de PIN
    private var pendingQrData: Map<String, Any>? = null

    // Launcher caméra
    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startQrScanner()
        else showError("Permission caméra refusée.")
    }

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val qrContent = result.data?.getStringExtra("qr_result") ?: return@registerForActivityResult
            handleQrContent(qrContent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pronote_import)

        repo = PronoteRepository(this)

        statusText       = findViewById(R.id.pronoteStatusText)
        statusIcon       = findViewById(R.id.pronoteStatusIcon)
        progressBar      = findViewById(R.id.pronoteProgressBar)
        scanQrButton     = findViewById(R.id.pronoteScanQrButton)
        reconnectButton  = findViewById(R.id.pronoteReconnectButton)
        clearCredsButton = findViewById(R.id.pronoteClearCredsButton)
        weekGroup        = findViewById(R.id.pronoteWeekGroup)
        radioWeek1       = findViewById(R.id.pronoteRadioWeek1)
        radioWeek2       = findViewById(R.id.pronoteRadioWeek2)
        infoText         = findViewById(R.id.pronoteInfoText)
        pinLayout        = findViewById(R.id.pronotePinLayout)
        pinInput         = findViewById(R.id.pronotePinInput)
        confirmPinButton = findViewById(R.id.pronoteConfirmPinButton)

        // Adapter les labels des semaines avec les vraies dates
        updateWeekLabels()

        // Afficher/cacher le bouton de reconnexion selon l'état des credentials
        reconnectButton.visibility  = if (repo.hasSavedCredentials()) View.VISIBLE else View.GONE
        clearCredsButton.visibility = if (repo.hasSavedCredentials()) View.VISIBLE else View.GONE

        scanQrButton.setOnClickListener { requestCameraAndScan() }

        reconnectButton.setOnClickListener {
            val weekOffset = if (radioWeek2.isChecked) 1 else 0
            doReconnect(weekOffset)
        }

        clearCredsButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Déconnecter Pronote")
                .setMessage("Supprimer les credentials sauvegardés ? Tu devras rescanner un QR code.")
                .setPositiveButton("Supprimer") { _, _ ->
                    repo.clearCredentials()
                    reconnectButton.visibility  = View.GONE
                    clearCredsButton.visibility = View.GONE
                    showStatus("Credentials supprimés.", "🔓")
                }
                .setNegativeButton("Annuler", null)
                .show()
        }

        confirmPinButton.setOnClickListener {
            val pin = pinInput.text.toString().trim()
            if (pin.length != 4) {
                pinInput.error = "4 chiffres requis"
                return@setOnClickListener
            }
            val qr = pendingQrData ?: return@setOnClickListener
            val weekOffset = if (radioWeek2.isChecked) 1 else 0
            doQrLogin(qr, pin, weekOffset)
        }
    }

    // ── Semaines ──────────────────────────────────────────────────────────────

    private fun updateWeekLabels() {
        val sdf = SimpleDateFormat("dd/MM", Locale.FRANCE)
        val cal = Calendar.getInstance()
        // Aller au lundi de la semaine courante
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val daysToMonday = (dayOfWeek - Calendar.MONDAY + 7) % 7
        cal.add(Calendar.DAY_OF_YEAR, -daysToMonday)
        val w1Start = sdf.format(cal.time)
        cal.add(Calendar.DAY_OF_YEAR, 4)
        val w1End = sdf.format(cal.time)

        cal.add(Calendar.DAY_OF_YEAR, 3) // Lundi suivant
        val w2Start = sdf.format(cal.time)
        cal.add(Calendar.DAY_OF_YEAR, 4)
        val w2End = sdf.format(cal.time)

        radioWeek1.text = "Semaine actuelle ($w1Start – $w1End)"
        radioWeek2.text = "Semaine suivante ($w2Start – $w2End)"
    }

    // ── QR Code ───────────────────────────────────────────────────────────────

    private fun requestCameraAndScan() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) {
            startQrScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startQrScanner() {
        val intent = Intent(this, QrScannerActivity::class.java)
        qrScanLauncher.launch(intent)
    }

    private fun handleQrContent(content: String) {
        Log.d(TAG, "QR content: $content")
        try {
            val json = JSONObject(content)
            // Vérifier que c'est bien un QR Pronote
            if (!json.has("jeton") && !json.has("login")) {
                showError("QR code non reconnu. Génère un QR code depuis Pronote → Paramètres → Mon compte.")
                return
            }
            // Parser en Map
            val type = object : com.google.gson.reflect.TypeToken<Map<String, Any>>() {}.type
            pendingQrData = gson.fromJson(content, type)

            // Demander le PIN
            pinLayout.visibility = View.VISIBLE
            pinInput.text?.clear()
            pinInput.requestFocus()
            showStatus("QR code scanné ✓ — Entre le PIN à 4 chiffres affiché avec le QR code.", "📱")
        } catch (e: Exception) {
            showError("QR code invalide : ${e.message}")
        }
    }

    // ── Connexions ────────────────────────────────────────────────────────────

    private fun doQrLogin(qrData: Map<String, Any>, pin: String, weekOffset: Int) {
        pinLayout.visibility = View.GONE
        setLoading(true, "Connexion à Pronote…")
        lifecycleScope.launch {
            when (val result = repo.loginWithQrCode(qrData, pin, weekOffset)) {
                is PronoteRepository.PronoteResult.Success -> {
                    Log.d(TAG, "QR login OK — ${result.data.size} cours")
                    // Reconnexion disponible désormais
                    reconnectButton.visibility  = View.VISIBLE
                    clearCredsButton.visibility = View.VISIBLE
                    // Importer les deux semaines d'un coup
                    importBothWeeks(result.data, weekOffset)
                }
                is PronoteRepository.PronoteResult.Error -> {
                    setLoading(false)
                    showError(result.message + (result.hint?.let { "\n💡 $it" } ?: ""))
                }
            }
        }
    }

    private fun doReconnect(weekOffset: Int) {
        setLoading(true, "Reconnexion par token…")
        lifecycleScope.launch {
            when (val result = repo.loginWithToken(weekOffset)) {
                is PronoteRepository.PronoteResult.Success -> {
                    Log.d(TAG, "Token login OK — ${result.data.size} cours")
                    importBothWeeks(result.data, weekOffset)
                }
                is PronoteRepository.PronoteResult.Error -> {
                    setLoading(false)
                    showError(result.message + (result.hint?.let { "\n💡 $it" } ?: ""))
                }
            }
        }
    }

    // ── Import dans l'app ─────────────────────────────────────────────────────

    /**
     * Convertit les cours Pronote en ClassItem et les renvoie à MainActivity.
     * On importe dans la semaine choisie ; l'autre semaine reste inchangée.
     */
    private fun importBothWeeks(courses: List<PronoteRepository.PronoteCourse>, weekOffset: Int) {
        val classItems = courses.map { c ->
            ClassItem(
                day    = c.day,
                time   = c.time,
                course = c.course,
                room   = c.room,
                week   = if (weekOffset == 0) 1 else 2
            )
        }

        val coursesJson = gson.toJson(classItems)
        val resultIntent = Intent().apply {
            putExtra(EXTRA_IMPORT_SUCCESS, true)
            if (weekOffset == 0) {
                putExtra(EXTRA_WEEK1_COURSES, coursesJson)
            } else {
                putExtra(EXTRA_WEEK2_COURSES, coursesJson)
            }
        }

        setLoading(false)
        showStatus("✓ ${classItems.size} cours importés avec succès !", "✅")

        // Retourner à MainActivity après un court délai pour que l'utilisateur voie le succès
        statusText.postDelayed({
            setResult(RESULT_OK, resultIntent)
            finish()
        }, 1200)
    }

    // ── UI helpers ────────────────────────────────────────────────────────────

    private fun setLoading(loading: Boolean, message: String = "") {
        progressBar.visibility  = if (loading) View.VISIBLE else View.GONE
        scanQrButton.isEnabled  = !loading
        reconnectButton.isEnabled = !loading
        if (loading) showStatus(message, "⏳")
    }

    private fun showStatus(message: String, icon: String = "ℹ️") {
        statusIcon.text = icon
        statusText.text = message
        statusText.setTextColor(ContextCompat.getColor(this, android.R.color.white))
    }

    private fun showError(message: String) {
        statusIcon.text = "❌"
        statusText.text = message
        statusText.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_light))
    }
}