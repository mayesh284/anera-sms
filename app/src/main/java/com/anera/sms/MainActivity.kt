package com.anera.sms

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader

data class PatientItem(
    val name: String,
    var phone: String,
    val date: String,
    var statusChildren: String = "في الانتظار",
    var statusMothers: String = "في الانتظار"
)

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnPickCsv: Button
    private lateinit var spinnerSim: Spinner
    private lateinit var tvCurrentRecipient: TextView
    private lateinit var tvCounter: TextView
    private lateinit var etCurrentPhone: EditText
    private lateinit var btnSavePhone: Button
    private lateinit var btnPrevPatient: Button
    private lateinit var btnNextPatient: Button

    // الرسالة 1: شق أطفال | الرسالة 2: شق أمهات
    private lateinit var etTemplate1: EditText
    private lateinit var tvPreviewMsg1: TextView
    private lateinit var btnSendMsg1: Button

    private lateinit var etTemplate2: EditText
    private lateinit var tvPreviewMsg2: TextView
    private lateinit var btnSendMsg2: Button

    private lateinit var tvQueuePreview: TextView

    private val patients = mutableListOf<PatientItem>()
    private var currentIndex = 0
    private var selectedSubscriptionId: Int? = null
    private val simSubIds = mutableListOf<Int?>()

    private val prefs by lazy {
        getSharedPreferences("anera_sms_prefs", Context.MODE_PRIVATE)
    }

    private val permissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val smsGranted = result[Manifest.permission.SEND_SMS] == true
            if (!smsGranted) {
                Toast.makeText(
                    this,
                    "يلزم السماح بصلاحية إرسال الرسائل SMS للإرسال المباشر من التطبيق",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                setupSimSpinner()
            }
        }

    private val pickFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let {
                try {
                    contentResolver.takePersistableUriPermission(
                        it,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                loadSpreadsheetFile(it)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        loadSavedTemplates()
        ensureRequiredPermissions()
        setupSimSpinner()
        setupListeners()
        refreshAllUi()
    }

    private fun bindViews() {
        tvStatus = findViewById(R.id.tvStatus)
        btnPickCsv = findViewById(R.id.btnPickCsv)
        spinnerSim = findViewById(R.id.spinnerSim)
        tvCurrentRecipient = findViewById(R.id.tvCurrentRecipient)
        tvCounter = findViewById(R.id.tvCounter)
        etCurrentPhone = findViewById(R.id.etCurrentPhone)
        btnSavePhone = findViewById(R.id.btnSavePhone)
        btnPrevPatient = findViewById(R.id.btnPrevPatient)
        btnNextPatient = findViewById(R.id.btnNextPatient)

        etTemplate1 = findViewById(R.id.etTemplate1)
        tvPreviewMsg1 = findViewById(R.id.tvPreviewMsg1)
        btnSendMsg1 = findViewById(R.id.btnSendMsg1)

        etTemplate2 = findViewById(R.id.etTemplate2)
        tvPreviewMsg2 = findViewById(R.id.tvPreviewMsg2)
        btnSendMsg2 = findViewById(R.id.btnSendMsg2)

        tvQueuePreview = findViewById(R.id.tvQueuePreview)
    }

    private fun ensureRequiredPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.SEND_SMS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (needed.isNotEmpty()) {
            permissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun loadSavedTemplates() {
        val defaultChildren =
            "مرحباً {name}، نذكّركم بموعد مراجعة الطفل في عيادة anera بتاريخ {date}. نرجو الحضور قبل الموعد بوقت مناسب."
        val defaultMothers =
            "مرحباً {name}، نذكّرك بموعد متابعة الأم في عيادة anera بتاريخ {date}. نسعد بخدمتكم ومتابعتكم الصحية."

        val savedChildren = prefs.getString("template_children", null)
        val savedMothers = prefs.getString("template_mothers", null)

        etTemplate1.setText(if (!savedChildren.isNullOrBlank()) savedChildren else defaultChildren)
        etTemplate2.setText(if (!savedMothers.isNullOrBlank()) savedMothers else defaultMothers)
    }

    private fun saveTemplates() {
        prefs.edit()
            .putString("template_children", etTemplate1.text.toString())
            .putString("template_mothers", etTemplate2.text.toString())
            .apply()
    }

    private fun setupSimSpinner() {
        val simLabels = mutableListOf("الشريحة الافتراضية للنظام")
        simSubIds.clear()
        simSubIds.add(null)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val subManager =
                    getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                @Suppress("DEPRECATION")
                val list = subManager.activeSubscriptionInfoList
                if (!list.isNullOrEmpty()) {
                    list.forEachIndexed { index, info ->
                        val carrier = info.carrierName?.toString()?.ifBlank { "شريحة ${index + 1}" }
                            ?: "شريحة ${index + 1}"
                        simLabels.add("SIM ${index + 1}: $carrier")
                        simSubIds.add(info.subscriptionId)
                    }
                }
            } catch (_: Exception) {
            }
        }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, simLabels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerSim.adapter = adapter
    }

    private fun setupListeners() {
        btnPickCsv.setOnClickListener {
            pickFileLauncher.launch(
                arrayOf(
                    "text/*",
                    "text/csv",
                    "text/comma-separated-values",
                    "text/tab-separated-values",
                    "application/csv",
                    "application/octet-stream"
                )
            )
        }

        spinnerSim.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                selectedSubscriptionId = simSubIds.getOrNull(position)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        btnSavePhone.setOnClickListener {
            val item = patients.getOrNull(currentIndex)
            if (item == null) {
                Toast.makeText(this, "لا يوجد سجل محدد لتعديل رقمه", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cleaned = cleanPhone(etCurrentPhone.text.toString())
            if (cleaned.length < 7) {
                Toast.makeText(this, "يرجى إدخال رقم جوال صحيح", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            item.phone = cleaned
            refreshAllUi()
            Toast.makeText(this, "تم حفظ الرقم: $cleaned", Toast.LENGTH_SHORT).show()
        }

        btnPrevPatient.setOnClickListener {
            if (patients.isNotEmpty() && currentIndex > 0) {
                currentIndex--
                refreshAllUi()
            }
        }

        btnNextPatient.setOnClickListener {
            if (patients.isNotEmpty() && currentIndex < patients.lastIndex) {
                currentIndex++
                refreshAllUi()
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                saveTemplates()
                updatePreviews()
            }

            override fun afterTextChanged(s: Editable?) {}
        }

        etTemplate1.addTextChangedListener(watcher)
        etTemplate2.addTextChangedListener(watcher)

        btnSendMsg1.setOnClickListener {
            sendMessageForCurrent(section = "children")
        }

        btnSendMsg2.setOnClickListener {
            sendMessageForCurrent(section = "mothers")
        }
    }

    private fun loadSpreadsheetFile(uri: Uri) {
        patients.clear()
        currentIndex = 0

        try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                    var lineIndex = 0
                    var looksLikeZipExcel = false

                    reader.forEachLine { rawLine ->
                        val line = rawLine.removePrefix("\uFEFF").trim()
                        if (line.startsWith("PK") && (line.contains("[Content_Types]") || line.contains("_rels/"))) {
                            looksLikeZipExcel = true
                        }
                        if (line.isNotBlank() && !looksLikeZipExcel) {
                            val delimiter = detectDelimiter(line)
                            val parts = splitRow(line, delimiter)

                            val firstCol = parts.getOrNull(0).orEmpty()
                            val secondCol = parts.getOrNull(1).orEmpty()
                            val isHeaderRow = lineIndex == 0 && (
                                firstCol.equals("name", ignoreCase = true) ||
                                    firstCol.contains("الاسم") ||
                                    firstCol.contains("اسم") ||
                                    secondCol.contains("رقم") ||
                                    secondCol.equals("phone", ignoreCase = true)
                                )

                            if (!isHeaderRow && parts.size >= 2) {
                                val rawName = parts.getOrNull(0).orEmpty().trim()
                                val rawPhone = parts.getOrNull(1).orEmpty()
                                val rawDate = parts.getOrNull(2).orEmpty().trim()

                                val cleanedPhone = cleanPhone(rawPhone)
                                if (rawName.isNotEmpty() && cleanedPhone.length >= 6) {
                                    patients.add(
                                        PatientItem(
                                            name = rawName,
                                            phone = cleanedPhone,
                                            date = rawDate.ifBlank { "حسب الموعد المحدد" }
                                        )
                                    )
                                }
                            }
                            lineIndex++
                        }
                    }

                    if (looksLikeZipExcel) {
                        tvStatus.text = "الملف بصيغة Excel مضغوطة (.xlsx) — احفظه كـ CSV UTF-8 ليُقرأ بدون رموز"
                        Toast.makeText(
                            this,
                            "يرجى حفظ ملف الإكسل بصيغة CSV UTF-8 ثم اختياره مرة أخرى",
                            Toast.LENGTH_LONG
                        ).show()
                        refreshAllUi()
                        return
                    }
                }
            }

            if (patients.isEmpty()) {
                tvStatus.text = "لم يتم العثور على أسماء وأرقام صالحة في الكشف"
                Toast.makeText(
                    this,
                    "تأكد أن الملف يحتوي على الاسم في العمود الأول والرقم في العمود الثاني",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                tvStatus.text = "تم تحميل ${patients.size} سجل بنجاح • anera"
                Toast.makeText(this, "تم تحميل ${patients.size} سجل", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            tvStatus.text = "تعذر قراءة الملف: ${e.localizedMessage ?: "خطأ غير متوقع"}"
            Toast.makeText(this, "حدث خطأ أثناء قراءة الملف", Toast.LENGTH_SHORT).show()
        }

        refreshAllUi()
    }

    private fun detectDelimiter(line: String): Char {
        val commas = line.count { it == ',' }
        val semicolons = line.count { it == ';' }
        val tabs = line.count { it == '\t' }
        return when {
            tabs >= commas && tabs >= semicolons && tabs > 0 -> '\t'
            semicolons > commas -> ';'
            else -> ','
        }
    }

    private fun splitRow(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false

        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == delimiter && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.clear()
                }
                else -> current.append(ch)
            }
        }
        result.add(current.toString().trim())
        return result.map { it.trim('"').trim() }
    }

    private fun sendMessageForCurrent(section: String) {
        val item = patients.getOrNull(currentIndex)
        if (item == null) {
            Toast.makeText(this, "اختر ملف الكشف أولاً", Toast.LENGTH_SHORT).show()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.SEND_SMS), 101)
            Toast.makeText(this, "يرجى الموافقة على صلاحية إرسال الرسائل SMS", Toast.LENGTH_SHORT).show()
            return
        }

        val phoneToSend = cleanPhone(etCurrentPhone.text.toString()).ifBlank { item.phone }
        item.phone = phoneToSend

        val isChildren = section == "children"
        val sectionLabel = if (isChildren) "شق أطفال" else "شق أمهات"
        val template = if (isChildren) etTemplate1.text.toString() else etTemplate2.text.toString()

        val finalMessage = buildMessage(template, item).trim()
        if (finalMessage.isEmpty() || phoneToSend.length < 7) {
            Toast.makeText(this, "تأكد من صحة رقم الجوال ونص الرسالة", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val base = getSystemService(SmsManager::class.java)
                if (selectedSubscriptionId != null) {
                    base.createForSubscriptionId(selectedSubscriptionId!!)
                } else {
                    base
                }
            } else {
                @Suppress("DEPRECATION")
                if (selectedSubscriptionId != null) {
                    SmsManager.getSmsManagerForSubscriptionId(selectedSubscriptionId!!)
                } else {
                    SmsManager.getDefault()
                }
            }

            if (finalMessage.length > 160) {
                val parts = smsManager.divideMessage(finalMessage)
                smsManager.sendMultipartTextMessage(phoneToSend, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(phoneToSend, null, finalMessage, null, null)
            }

            if (isChildren) {
                item.statusChildren = "تم الإرسال ($sectionLabel)"
            } else {
                item.statusMothers = "تم الإرسال ($sectionLabel)"
            }

            tvStatus.text = "تم إرسال رسالة ($sectionLabel) إلى ${item.name} ($phoneToSend)"
            Toast.makeText(this, "تم إرسال رسالة $sectionLabel بنجاح", Toast.LENGTH_SHORT).show()

            if (currentIndex < patients.lastIndex) {
                currentIndex++
            }
        } catch (e: Exception) {
            if (isChildren) {
                item.statusChildren = "فشل الإرسال"
            } else {
                item.statusMothers = "فشل الإرسال"
            }
            tvStatus.text = "فشل الإرسال إلى ${item.name}: ${e.localizedMessage ?: "خطأ"}"
            Toast.makeText(this, "تعذر إرسال الرسالة من الجهاز", Toast.LENGTH_SHORT).show()
        }

        refreshAllUi()
    }

    private fun buildMessage(template: String, item: PatientItem): String {
        return template
            .replace("{name}", item.name)
            .replace("{date}", item.date)
            .replace("{phone}", item.phone)
    }

    private fun cleanPhone(input: String): String {
        val arabicDigits = "٠١٢٣٤٥٦٧٨٩"
        val sb = StringBuilder()
        for (ch in input.trim()) {
            val idx = arabicDigits.indexOf(ch)
            when {
                idx >= 0 -> sb.append(idx)
                ch.isDigit() || (ch == '+' && sb.isEmpty()) -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun refreshAllUi() {
        val current = patients.getOrNull(currentIndex)
        if (current != null) {
            tvCurrentRecipient.text = "المستلم: ${current.name} • الموعد: ${current.date}"
            tvCounter.text = "${currentIndex + 1} / ${patients.size}"
            if (etCurrentPhone.text.toString() != current.phone) {
                etCurrentPhone.setText(current.phone)
            }
        } else {
            tvCurrentRecipient.text = "المستلم الحالي: لا يوجد سجل محمّل"
            tvCounter.text = "0 / 0"
            etCurrentPhone.setText("")
        }

        btnPrevPatient.isEnabled = patients.isNotEmpty() && currentIndex > 0
        btnNextPatient.isEnabled = patients.isNotEmpty() && currentIndex < patients.lastIndex

        updatePreviews()
        updateQueuePreview()
    }

    private fun updatePreviews() {
        val sample = patients.getOrNull(currentIndex) ?: PatientItem(
            name = "مراجع أنيرا",
            phone = "0590000000",
            date = "2026-12-20"
        )
        tvPreviewMsg1.text = "معاينة رسالة شق أطفال:\n${buildMessage(etTemplate1.text.toString(), sample)}"
        tvPreviewMsg2.text = "معاينة رسالة شق أمهات:\n${buildMessage(etTemplate2.text.toString(), sample)}"
    }

    private fun updateQueuePreview() {
        if (patients.isEmpty()) {
            tvQueuePreview.text = "القائمة فارغة."
            return
        }

        val lines = patients.mapIndexed { idx, p ->
            val marker = if (idx == currentIndex) "▶ " else ""
            "${idx + 1}. ${marker}${p.name} (${p.phone}) — ${p.date}\n   [أطفال: ${p.statusChildren} | أمهات: ${p.statusMothers}]"
        }
        tvQueuePreview.text = lines.joinToString("\n\n")
    }
}
