package com.anera.sms

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader

data class PatientItem(
    val id: Int,
    val name: String,
    val phone: String,
    val appointmentDate: String = "",
    var status: String = "في الانتظار"
)

class MainActivity : AppCompatActivity() {

    private lateinit var btnPickCsv: Button
    private lateinit var btnSendNext: Button
    private lateinit var spinnerSim: Spinner
    private lateinit var etTemplate: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvQueuePreview: TextView

    private val patients = mutableListOf<PatientItem>()
    private var currentIndex = 0
    private var simSubscriptions: List<SubscriptionInfo> = emptyList()

    private val smsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val smsGranted = result[Manifest.permission.SEND_SMS] == true
            if (smsGranted) {
                loadSimSubscriptions()
                sendCurrentPatientSms()
            } else {
                Toast.makeText(this, "يلزم منح صلاحية إرسال الرسائل SMS.", Toast.LENGTH_LONG).show()
            }
        }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                loadCsvFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnPickCsv = findViewById(R.id.btnPickCsv)
        btnSendNext = findViewById(R.id.btnSendNext)
        spinnerSim = findViewById(R.id.spinnerSim)
        etTemplate = findViewById(R.id.etTemplate)
        tvStatus = findViewById(R.id.tvStatus)
        tvQueuePreview = findViewById(R.id.tvQueuePreview)

        btnPickCsv.setOnClickListener {
            filePickerLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*"))
        }

        btnSendNext.setOnClickListener {
            ensurePermissionsAndSend()
        }

        loadSimSubscriptions()
    }

    private fun loadSimSubscriptions() {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPhonePerm) {
            spinnerSim.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("الشريحة الافتراضية للنظام")
            )
            return
        }

        val subManager = getSystemService(SubscriptionManager::class.java)
        val activeList = subManager?.activeSubscriptionInfoList.orEmpty()
        simSubscriptions = activeList

        val labels = if (activeList.isEmpty()) {
            listOf("الشريحة الافتراضية للنظام")
        } else {
            activeList.mapIndexed { idx, info ->
                val carrier = info.carrierName?.toString().orEmpty()
                "SIM ${idx + 1} (${info.simSlotIndex + 1}) - $carrier"
            }
        }

        spinnerSim.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
    }

    private fun loadCsvFromUri(uri: Uri) {
        patients.clear()
        currentIndex = 0

        try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                    var lineNumber = 0
                    reader.forEachLine { rawLine ->
                        lineNumber++
                        val cleanLine = rawLine.removePrefix("\uFEFF").trim()
                        if (cleanLine.isEmpty()) return@forEachLine

                        val cols = splitCsvLine(cleanLine)
                        if (cols.size < 2) return@forEachLine

                        val col0 = cols[0].trim()
                        val col1 = cols[1].trim()
                        if (lineNumber == 1 && (col0.contains("name", true) || col0.contains("اسم"))) {
                            return@forEachLine
                        }

                        val dateVal = if (cols.size >= 3) cols[2].trim() else ""
                        patients.add(
                            PatientItem(
                                id = patients.size + 1,
                                name = col0,
                                phone = col1,
                                appointmentDate = dateVal
                            )
                        )
                    }
                }
            }

            tvStatus.text = "تم تحميل ${patients.size} مريضاً. التالي: ${patients.firstOrNull()?.name ?: "-"}"
            renderQueuePreview()
        } catch (e: Exception) {
            tvStatus.text = "تعذّر قراءة الملف: ${e.message}"
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false

        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
        }
        result.add(current.toString())
        return result
    }

    private fun ensurePermissionsAndSend() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.SEND_SMS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE)
        }

        if (needed.isNotEmpty()) {
            smsPermissionLauncher.launch(needed.toTypedArray())
        } else {
            loadSimSubscriptions()
            sendCurrentPatientSms()
        }
    }

    private fun sendCurrentPatientSms() {
        if (patients.isEmpty()) {
            Toast.makeText(this, "اختر ملف CSV أولاً.", Toast.LENGTH_SHORT).show()
            return
        }

        while (currentIndex < patients.size && patients[currentIndex].status == "تم الإرسال") {
            currentIndex++
        }

        if (currentIndex >= patients.size) {
            tvStatus.text = "اكتمل إرسال جميع الرسائل (${patients.size}/${patients.size})."
            renderQueuePreview()
            return
        }

        val patient = patients[currentIndex]
        val cleanPhone = patient.phone.replace(Regex("[^+0-9]"), "")
        if (cleanPhone.isEmpty()) {
            patient.status = "رقم غير صالح"
            currentIndex++
            renderQueuePreview()
            return
        }

        val message = etTemplate.text.toString()
            .replace("{name}", patient.name)
            .replace("{date}", patient.appointmentDate)

        try {
            val smsManager = getSelectedSmsManager()
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(cleanPhone, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(cleanPhone, null, message, null, null)
            }

            patient.status = "تم الإرسال"
            currentIndex++
            val nextName = patients.getOrNull(currentIndex)?.name ?: "انتهت القائمة"
            tvStatus.text = "أُرسلت إلى ${patient.name} ($cleanPhone) | التالي: $nextName"
        } catch (e: Exception) {
            patient.status = "فشل الإرسال"
            tvStatus.text = "خطأ أثناء الإرسال لـ ${patient.name}: ${e.message}"
        }

        renderQueuePreview()
    }

    @Suppress("DEPRECATION")
    private fun getSelectedSmsManager(): SmsManager {
        val pos = spinnerSim.selectedItemPosition
        if (simSubscriptions.isNotEmpty() && pos in simSubscriptions.indices) {
            val subId = simSubscriptions[pos].subscriptionId
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java).createForSubscriptionId(subId)
            } else {
                SmsManager.getSmsManagerForSubscriptionId(subId)
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        }
    }

    private fun renderQueuePreview() {
        if (patients.isEmpty()) {
            tvQueuePreview.text = "القائمة فارغة."
            return
        }
        val text = patients.joinToString("\n") { p ->
            "${p.id}. ${p.name} | ${p.phone} | ${p.appointmentDate} -> ${p.status}"
        }
        tvQueuePreview.text = text
    }
}
