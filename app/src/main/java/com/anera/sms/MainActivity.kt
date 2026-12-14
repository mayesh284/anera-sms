package com.anera.sms

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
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
import android.util.Xml
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

data class PatientRecord(
    val id: Int,
    val name: String,
    var phone: String,
    val date: String,
    var category: String, // "أطفال" أو "أمهات"
    var isSent: Boolean = false,
    var isDuplicate: Boolean = false
)

enum class FilterMode {
    ALL, REMAINING, SENT
}

class MainActivity : AppCompatActivity() {

    private lateinit var tvProgressLabel: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnPickFile: Button
    private lateinit var spinnerSim: Spinner

    private lateinit var tvActiveBadge: TextView
    private lateinit var tvCategoryTag: TextView
    private lateinit var tvRecipientName: TextView
    private lateinit var tvRecipientDate: TextView
    private lateinit var etPhone: EditText
    private lateinit var btnUpdatePhone: Button
    private lateinit var btnModeChildren: Button
    private lateinit var btnModeMothers: Button
    private lateinit var etMessageBody: EditText
    private lateinit var btnSendNow: Button
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnMarkSentSkip: Button
    private lateinit var btnCopyText: Button

    private lateinit var etSearch: EditText
    private lateinit var btnFilterAll: Button
    private lateinit var btnFilterRemaining: Button
    private lateinit var btnFilterSent: Button
    private lateinit var tvListInfo: TextView

    private val records = mutableListOf<PatientRecord>()
    private var visibleIndices = listOf<Int>()
    private var currentActiveIndex = -1
    private var currentFilter = FilterMode.ALL
    private var selectedSubId: Int? = null
    private val simSubIds = mutableListOf<Int?>()

    private var childrenTemplate =
        "ولي الطفل/ة {name}\nيرجى التوجه غداً إلى مركز أنيرا (خانيونس - شارع العطار) عيادة الأم والطفل لمتابعة موعد الطفل بتاريخ {date}."
    private var mothersTemplate =
        "مرحباً {name}\nنذكّركم بموعد المتابعة في مركز أنيرا (خانيونس - شارع العطار) عيادة الأم والطفل بتاريخ {date}."
    private var isUpdatingEditor = false

    private val prefs by lazy {
        getSharedPreferences("anera_sms_prefs", Context.MODE_PRIVATE)
    }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                loadSpreadsheetFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        loadSavedTemplates()
        setupSimSpinner()
        setupListeners()
        requestNeededPermissions()

        etMessageBody.setText(childrenTemplate)
        refreshUi()
    }

    private fun bindViews() {
        tvProgressLabel = findViewById(R.id.tvProgressLabel)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        btnPickFile = findViewById(R.id.btnPickFile)
        spinnerSim = findViewById(R.id.spinnerSim)

        tvActiveBadge = findViewById(R.id.tvActiveBadge)
        tvCategoryTag = findViewById(R.id.tvCategoryTag)
        tvRecipientName = findViewById(R.id.tvRecipientName)
        tvRecipientDate = findViewById(R.id.tvRecipientDate)
        etPhone = findViewById(R.id.etPhone)
        btnUpdatePhone = findViewById(R.id.btnUpdatePhone)
        btnModeChildren = findViewById(R.id.btnModeChildren)
        btnModeMothers = findViewById(R.id.btnModeMothers)
        etMessageBody = findViewById(R.id.etMessageBody)
        btnSendNow = findViewById(R.id.btnSendNow)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnMarkSentSkip = findViewById(R.id.btnMarkSentSkip)
        btnCopyText = findViewById(R.id.btnCopyText)

        etSearch = findViewById(R.id.etSearch)
        btnFilterAll = findViewById(R.id.btnFilterAll)
        btnFilterRemaining = findViewById(R.id.btnFilterRemaining)
        btnFilterSent = findViewById(R.id.btnFilterSent)
        tvListInfo = findViewById(R.id.tvListInfo)
    }

    private fun loadSavedTemplates() {
        childrenTemplate = prefs.getString("tpl_children", childrenTemplate) ?: childrenTemplate
        mothersTemplate = prefs.getString("tpl_mothers", mothersTemplate) ?: mothersTemplate
    }

    private fun saveCurrentTemplateForCategory(category: String, text: String) {
        if (category == "أمهات") {
            mothersTemplate = text
            prefs.edit().putString("tpl_mothers", text).apply()
        } else {
            childrenTemplate = text
            prefs.edit().putString("tpl_children", text).apply()
        }
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.SEND_SMS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 101)
        }
    }

    private fun setupSimSpinner() {
        val labels = mutableListOf("الشريحة الافتراضية للنظام")
        simSubIds.clear()
        simSubIds.add(null)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            try {
                val subManager = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val list = subManager.activeSubscriptionInfoList
                if (!list.isNullOrEmpty()) {
                    for ((idx, info) in list.withIndex()) {
                        val simName = info.displayName?.toString()?.takeIf { it.isNotBlank() } ?: "شريحة ${idx + 1}"
                        labels.add("SIM ${idx + 1}: $simName")
                        simSubIds.add(info.subscriptionId)
                    }
                }
            } catch (_: Exception) {
            }
        }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerSim.adapter = adapter

        spinnerSim.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedSubId = simSubIds.getOrNull(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupListeners() {
        btnPickFile.setOnClickListener {
            filePickerLauncher.launch(
                arrayOf(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-excel",
                    "text/csv",
                    "text/comma-separated-values",
                    "text/tab-separated-values",
                    "text/plain",
                    "application/octet-stream",
                    "*/*"
                )
            )
        }

        btnUpdatePhone.setOnClickListener {
            val rec = currentRecord() ?: return@setOnClickListener
            val cleaned = normalizePhone(etPhone.text.toString())
            if (cleaned.length < 7) {
                Toast.makeText(this, "يرجى إدخال رقم جوال صحيح", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            rec.phone = cleaned
            markDuplicates()
            refreshUi()
            Toast.makeText(this, "تم تحديث الرقم: $cleaned", Toast.LENGTH_SHORT).show()
        }

        btnModeChildren.setOnClickListener {
            val rec = currentRecord()
            if (rec != null) {
                rec.category = "أطفال"
            }
            setEditorText(childrenTemplate)
            refreshUi()
        }

        btnModeMothers.setOnClickListener {
            val rec = currentRecord()
            if (rec != null) {
                rec.category = "أمهات"
            }
            setEditorText(mothersTemplate)
            refreshUi()
        }

        etMessageBody.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingEditor) return
                val text = s?.toString() ?: ""
                val cat = currentRecord()?.category ?: "أطفال"
                saveCurrentTemplateForCategory(cat, text)
            }
        })

        btnSendNow.setOnClickListener {
            sendCurrentRecord()
        }

        btnPrev.setOnClickListener {
            moveStep(-1)
        }

        btnNext.setOnClickListener {
            moveStep(1)
        }

        btnMarkSentSkip.setOnClickListener {
            val rec = currentRecord() ?: return@setOnClickListener
            rec.isSent = true
            moveStep(1)
            refreshUi()
        }

        btnCopyText.setOnClickListener {
            val msg = buildPreviewMessage(currentRecord())
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("anera_sms", msg))
            Toast.makeText(this, "تم نسخ نص الرسالة", Toast.LENGTH_SHORT).show()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                rebuildVisibleIndices()
                renderListInfo()
            }
        })

        btnFilterAll.setOnClickListener {
            currentFilter = FilterMode.ALL
            updateFilterButtons()
            rebuildVisibleIndices()
            renderListInfo()
        }

        btnFilterRemaining.setOnClickListener {
            currentFilter = FilterMode.REMAINING
            updateFilterButtons()
            rebuildVisibleIndices()
            renderListInfo()
        }

        btnFilterSent.setOnClickListener {
            currentFilter = FilterMode.SENT
            updateFilterButtons()
            rebuildVisibleIndices()
            renderListInfo()
        }
    }

    private fun setEditorText(text: String) {
        isUpdatingEditor = true
        etMessageBody.setText(text)
        etMessageBody.setSelection(etMessageBody.text.length)
        isUpdatingEditor = false
    }

    private fun updateFilterButtons() {
        btnFilterAll.setBackgroundColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.ALL) R.color.anera_blue else R.color.bg_screen)
        )
        btnFilterAll.setTextColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.ALL) R.color.bg_card else R.color.text_primary)
        )

        btnFilterRemaining.setBackgroundColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.REMAINING) R.color.anera_blue else R.color.bg_screen)
        )
        btnFilterRemaining.setTextColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.REMAINING) R.color.bg_card else R.color.text_primary)
        )

        btnFilterSent.setBackgroundColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.SENT) R.color.anera_blue else R.color.bg_screen)
        )
        btnFilterSent.setTextColor(
            ContextCompat.getColor(this, if (currentFilter == FilterMode.SENT) R.color.bg_card else R.color.text_primary)
        )
    }

    private fun loadSpreadsheetFromUri(uri: Uri) {
        try {
            val rows = mutableListOf<List<String>>()
            contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readBytes()
                if (isZipXlsx(bytes)) {
                    rows.addAll(parseXlsxRows(bytes.inputStream()))
                } else {
                    rows.addAll(parseDelimitedRows(bytes.inputStream()))
                }
            }

            val parsed = convertRowsToRecords(rows)
            if (parsed.isEmpty()) {
                tvStatus.text = "لم يتم العثور على سجلات صالحة في الملف"
                Toast.makeText(this, "الملف فارغ أو لا يحتوي على أرقام جوال واضحة", Toast.LENGTH_LONG).show()
                return
            }

            records.clear()
            records.addAll(parsed)
            markDuplicates()
            currentActiveIndex = 0
            currentFilter = FilterMode.ALL
            updateFilterButtons()

            val firstCat = records[0].category
            setEditorText(if (firstCat == "أمهات") mothersTemplate else childrenTemplate)

            tvStatus.text = "تم تحميل ${records.size} سجل بنجاح"
            refreshUi()
            Toast.makeText(this, "تم تحميل ${records.size} سجل", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            tvStatus.text = "خطأ أثناء قراءة الملف: ${e.localizedMessage ?: "تعذر القراءة"}"
            Toast.makeText(this, "تعذر قراءة الملف: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun isZipXlsx(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()
    }

    private fun parseXlsxRows(input: InputStream): List<List<String>> {
        val sharedStrings = mutableListOf<String>()
        val sheetsXml = mutableListOf<ByteArray>()

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase()
                if (!entry.isDirectory) {
                    if (name.endsWith("sharedstrings.xml")) {
                        sharedStrings.addAll(extractSharedStrings(zis.readBytes().inputStream()))
                    } else if (name.contains("worksheets/sheet") && name.endsWith(".xml")) {
                        sheetsXml.add(zis.readBytes())
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (sheetsXml.isEmpty()) return emptyList()
        return extractSheetRows(sheetsXml.first().inputStream(), sharedStrings)
    }

    private fun extractSharedStrings(input: InputStream): List<String> {
        val list = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setInput(input, "UTF-8")

        var event = parser.eventType
        var inSi = false
        val currentText = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "si") {
                        inSi = true
                        currentText.setLength(0)
                    } else if (inSi && parser.name == "t") {
                        currentText.append(parser.nextText())
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "si" && inSi) {
                        list.add(currentText.toString().trim())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun extractSheetRows(input: InputStream, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = Xml.newPullParser()
        parser.setInput(input, "UTF-8")

        var event = parser.eventType
        var currentRow = mutableListOf<String>()
        var cellType: String? = null
        var cellRef: String? = null
        var valueText = ""
        var inlineText = ""

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> currentRow = mutableListOf()
                        "c" -> {
                            cellType = parser.getAttributeValue(null, "t")
                            cellRef = parser.getAttributeValue(null, "r")
                            valueText = ""
                            inlineText = ""
                        }
                        "v" -> {
                            if (event == XmlPullParser.START_TAG) {
                                valueText = parser.nextText()
                            }
                        }
                        "t" -> {
                            inlineText += parser.nextText()
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "c" -> {
                            val resolved = when (cellType) {
                                "s" -> {
                                    val idx = valueText.trim().toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                                }
                                "inlineStr" -> inlineText
                                else -> valueText
                            }.trim()

                            val colIndex = columnIndexFromRef(cellRef)
                            if (colIndex != null && colIndex >= 0) {
                                while (currentRow.size <= colIndex) {
                                    currentRow.add("")
                                }
                                currentRow[colIndex] = resolved
                            } else {
                                currentRow.add(resolved)
                            }
                        }
                        "row" -> {
                            if (currentRow.any { it.isNotBlank() }) {
                                rows.add(currentRow)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnIndexFromRef(ref: String?): Int? {
        if (ref.isNullOrBlank()) return null
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return null
        var result = 0
        for (ch in letters) {
            result = result * 26 + (ch.code - 'A'.code + 1)
        }
        return result - 1
    }

    private fun parseDelimitedRows(input: InputStream): List<List<String>> {
        val result = mutableListOf<List<String>>()
        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.trim().removePrefix("\uFEFF")
                if (trimmed.isNotEmpty()) {
                    val delimiter = if (trimmed.contains('\t')) '\t' else if (trimmed.contains(';')) ';' else ','
                    val parts = splitDelimitedLine(trimmed, delimiter).map { it.trim().removeSurrounding("\"") }
                    if (parts.any { it.isNotBlank() }) {
                        result.add(parts)
                    }
                }
                line = reader.readLine()
            }
        }
        return result
    }

    private fun splitDelimitedLine(line: String, delimiter: Char): List<String> {
        val cells = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == delimiter && !inQuotes -> {
                    cells.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        cells.add(sb.toString())
        return cells
    }

    private fun convertRowsToRecords(rows: List<List<String>>): List<PatientRecord> {
        val list = mutableListOf<PatientRecord>()
        var nextId = 1

        for ((rowIndex, row) in rows.withIndex()) {
            val nonEmpty = row.map { it.trim() }.filter { it.isNotEmpty() }
            if (nonEmpty.isEmpty()) continue

            if (rowIndex == 0 && looksLikeHeaderRow(nonEmpty)) {
                continue
            }

            var detectedPhone = ""
            var detectedName = ""
            var detectedDate = ""
            var detectedCategory = "أطفال"

            for (cell in nonEmpty) {
                val digitsOnly = normalizePhone(cell)
                if (detectedPhone.isEmpty() && isLikelyPhoneNumber(cell, digitsOnly)) {
                    detectedPhone = digitsOnly
                    continue
                }
                if (cell.contains("أم") || cell.contains("أمهات") || cell.equals("mother", true) || cell.equals("mothers", true)) {
                    detectedCategory = "أمهات"
                } else if (cell.contains("طفل") || cell.contains("أطفال") || cell.equals("child", true) || cell.equals("children", true)) {
                    detectedCategory = "أطفال"
                }

                if (detectedDate.isEmpty() && looksLikeDate(cell)) {
                    detectedDate = cell
                    continue
                }
                if (detectedName.isEmpty() && cell.any { it.isLetter() } && !isLikelyPhoneNumber(cell, digitsOnly)) {
                    detectedName = cell
                }
            }

            if (detectedPhone.length >= 7) {
                val finalName = if (detectedName.isNotBlank()) detectedName else "مراجع أنيرا $nextId"
                list.add(
                    PatientRecord(
                        id = nextId++,
                        name = finalName,
                        phone = detectedPhone,
                        date = if (detectedDate.isNotBlank()) detectedDate else "حسب الموعد المحدد",
                        category = detectedCategory
                    )
                )
            }
        }
        return list
    }

    private fun looksLikeHeaderRow(cells: List<String>): Boolean {
        val joined = cells.joinToString(" ").lowercase()
        val keywords = listOf("اسم", "جوال", "موبايل", "هاتف", "رقم", "موعد", "تاريخ", "name", "phone", "mobile", "date")
        return keywords.any { joined.contains(it) } && cells.none { normalizePhone(it).length >= 8 }
    }

    private fun isLikelyPhoneNumber(raw: String, normalized: String): Boolean {
        if (normalized.length < 7 || normalized.length > 15) return false
        val letterCount = raw.count { it.isLetter() }
        return letterCount == 0 && normalized.all { it.isDigit() }
    }

    private fun looksLikeDate(cell: String): Boolean {
        val hasSlashOrDash = cell.contains("/") || cell.contains("-") || cell.contains(":")
        val digitCount = cell.count { it.isDigit() }
        return hasSlashOrDash && digitCount >= 4
    }

    private fun normalizePhone(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                in '٠'..'٩' -> sb.append((ch.code - '٠'.code + '0'.code).toChar())
                in '۰'..'۹' -> sb.append((ch.code - '۰'.code + '0'.code).toChar())
            }
        }
        return sb.toString()
    }

    private fun markDuplicates() {
        val countMap = mutableMapOf<String, Int>()
        for (r in records) {
            if (r.phone.isNotBlank()) {
                countMap[r.phone] = (countMap[r.phone] ?: 0) + 1
            }
        }
        for (r in records) {
            r.isDuplicate = (countMap[r.phone] ?: 0) > 1
        }
    }

    private fun currentRecord(): PatientRecord? {
        return if (currentActiveIndex in records.indices) records[currentActiveIndex] else null
    }

    private fun buildPreviewMessage(rec: PatientRecord?): String {
        val template = etMessageBody.text.toString()
        if (rec == null) {
            return template
                .replace("{name}", "مراجع أنيرا")
                .replace("{date}", "حسب الموعد")
                .replace("{phone}", "")
        }
        return template
            .replace("{name}", rec.name)
            .replace("{date}", rec.date)
            .replace("{phone}", rec.phone)
    }

    private fun sendCurrentRecord() {
        val rec = currentRecord()
        if (rec == null) {
            Toast.makeText(this, "اختر ملف إكسل أولاً", Toast.LENGTH_SHORT).show()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions()
            Toast.makeText(this, "يرجى منح صلاحية إرسال الرسائل أولاً", Toast.LENGTH_SHORT).show()
            return
        }

        val phoneToSend = normalizePhone(etPhone.text.toString()).ifBlank { rec.phone }
        if (phoneToSend.length < 7) {
            Toast.makeText(this, "رقم الجوال غير صالح", Toast.LENGTH_SHORT).show()
            return
        }
        rec.phone = phoneToSend

        val message = buildPreviewMessage(rec).trim()
        if (message.isEmpty()) {
            Toast.makeText(this, "نص الرسالة فارغ", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val smsManager: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val subId = selectedSubId ?: SubscriptionManager.getDefaultSmsSubscriptionId()
                val baseManager = getSystemService(SmsManager::class.java)
                if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    baseManager.createForSubscriptionId(subId)
                } else {
                    baseManager
                }
            } else {
                @Suppress("DEPRECATION")
                if (selectedSubId != null) {
                    SmsManager.getSmsManagerForSubscriptionId(selectedSubId!!)
                } else {
                    SmsManager.getDefault()
                }
            }

            if (smsManager == null) {
                Toast.makeText(this, "تعذر الوصول إلى خدمة الرسائل", Toast.LENGTH_SHORT).show()
                return
            }

            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(phoneToSend, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(phoneToSend, null, message, null, null)
            }

            rec.isSent = true
            Toast.makeText(this, "تم إرسال الرسالة إلى ${rec.name}", Toast.LENGTH_SHORT).show()
            moveStep(1)
            refreshUi()
        } catch (e: Exception) {
            Toast.makeText(this, "فشل الإرسال: ${e.localizedMessage ?: "تحقق من الرصيد أو الشريحة"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun moveStep(delta: Int) {
        if (records.isEmpty()) return
        val next = currentActiveIndex + delta
        if (next in records.indices) {
            currentActiveIndex = next
            val rec = records[currentActiveIndex]
            setEditorText(if (rec.category == "أمهات") mothersTemplate else childrenTemplate)
            refreshUi()
        } else {
            Toast.makeText(this, if (delta > 0) "وصلت لنهاية القائمة" else "أنت في أول سجل", Toast.LENGTH_SHORT).show()
        }
    }

    private fun rebuildVisibleIndices() {
        val query = etSearch.text.toString().trim().lowercase()
        val list = mutableListOf<Int>()
        for (i in records.indices) {
            val r = records[i]
            val matchesFilter = when (currentFilter) {
                FilterMode.ALL -> true
                FilterMode.REMAINING -> !r.isSent
                FilterMode.SENT -> r.isSent
            }
            val matchesQuery = query.isEmpty() ||
                r.name.lowercase().contains(query) ||
                r.phone.lowercase().contains(query) ||
                r.date.lowercase().contains(query)

            if (matchesFilter && matchesQuery) {
                list.add(i)
            }
        }
        visibleIndices = list
    }

    private fun refreshUi() {
        val total = records.size
        val sentCount = records.count { it.isSent }

        tvProgressLabel.text = "$sentCount من $total"
        progressBar.progress = if (total > 0) ((sentCount * 100) / total) else 0

        val rec = currentRecord()
        if (rec == null) {
            tvActiveBadge.text = "وضع الإرسال الفردي السريع • الحالة 0 من 0"
            tvCategoryTag.text = "أطفال"
            tvRecipientName.text = "لا يوجد سجل محمّل"
            tvRecipientDate.text = "الموعد: -"
            etPhone.setText("")
        } else {
            val dupLabel = if (rec.isDuplicate) " • [مكرر]" else ""
            val statusLabel = if (rec.isSent) " • مرسل" else " • متبقي"
            tvActiveBadge.text = "سجل ${currentActiveIndex + 1} من $total$statusLabel$dupLabel"
            tvCategoryTag.text = rec.category
            tvRecipientName.text = rec.name
            tvRecipientDate.text = "الموعد: ${rec.date}"
            if (etPhone.text.toString() != rec.phone) {
                etPhone.setText(rec.phone)
            }
        }

        rebuildVisibleIndices()
        renderListInfo()
    }

    private fun renderListInfo() {
        if (records.isEmpty()) {
            tvListInfo.text = "القائمة فارغة — اختر ملف إكسل لعرض السجلات."
            return
        }

        val sb = StringBuilder()
        sb.append("المعروض: ${visibleIndices.size} من أصل ${records.size}\n\n")

        val displayLimit = minOf(visibleIndices.size, 30)
        for (i in 0 until displayLimit) {
            val idx = visibleIndices[i]
            val r = records[idx]
            val mark = if (r.isSent) "[مرسل]" else "[متبقي]"
            val dup = if (r.isDuplicate) " [مكرر]" else ""
            val activeMark = if (idx == currentActiveIndex) " ◄ النشط" else ""
            sb.append("${idx + 1}. ${r.name} | ${r.phone} | ${r.category} $mark$dup$activeMark\n")
        }

        if (visibleIndices.size > displayLimit) {
            sb.append("\n... يوجد ${visibleIndices.size - displayLimit} سجل إضافي (استخدم البحث للوصول السريع).")
        }

        tvListInfo.text = sb.toString().trim()
    }
}
