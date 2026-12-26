package com.bong.reno7zvoiceauto

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentProviderOperation
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var swAutoSave: SwitchCompat
    private lateinit var tvLog: TextView
    private lateinit var scrollLog: ScrollView
    private var recognizer: SpeechRecognizer? = null
    private var pendingContact: Pair<String, String>? = null

    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startListening() else log("Chưa cấp quyền micro")
        }

    private val contactPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val contact = pendingContact
            pendingContact = null
            if (contact != null) {
                if (granted) writeContact(contact.first, contact.second)
                else log("Chưa cấp quyền ghi danh bạ")
            }
        }

    private val saveByName = Regex(
        """^lưu\s+danh\s+bạ\s+(.+?)\s+(?:số\s+)?((?:\+|0|84)[\d\s.\-()]*)$""",
        RegexOption.IGNORE_CASE
    )
    private val saveByNumber = Regex(
        """^lưu\s+số\s+(\+?\d[\d\s.\-()]*?)\s+tên\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val openApp = Regex(
        """^mở\s+(?:(?:ứng\s+dụng|app)\s+)?(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val aliases = mapOf(
        "fb" to "facebook",
        "zl" to "zalo",
        "yt" to "youtube",
        "tt" to "tiktok",
        "mess" to "messenger",
        "cài đặt" to "settings",
        "máy ảnh" to "camera"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        swAutoSave = findViewById(R.id.swAutoSave)
        tvLog = findViewById(R.id.tvLog)
        scrollLog = findViewById(R.id.scrollLog)
        val edtCommand = findViewById<EditText>(R.id.edtCommand)

        val prefs = getPreferences(MODE_PRIVATE)
        swAutoSave.isChecked = prefs.getBoolean("auto_save", false)
        swAutoSave.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("auto_save", checked).apply()
        }

        findViewById<Button>(R.id.btnListen).setOnClickListener {
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) startListening()
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        findViewById<Button>(R.id.btnRun).setOnClickListener {
            handleCommand(edtCommand.text.toString())
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun log(message: String) {
        tvLog.append("• $message\n")
        scrollLog.post { scrollLog.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            log("Máy chưa có dịch vụ nhận giọng nói (cài/bật ứng dụng Google)")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = log("Đang nghe...")
                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (text == null) log("Không nghe rõ") else handleCommand(text)
                }
                override fun onError(error: Int) = log("Lỗi nhận giọng nói: mã $error")
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
        recognizer?.startListening(intent)
    }

    private fun handleCommand(raw: String) {
        val command = Normalizer.normalize(raw, Normalizer.Form.NFC).trim().trimEnd('.', '!', '?')
        if (command.isEmpty()) return
        log("Lệnh: $command")

        saveByName.find(command)?.let {
            saveContact(it.groupValues[1], it.groupValues[2])
            return
        }
        saveByNumber.find(command)?.let {
            saveContact(it.groupValues[2], it.groupValues[1])
            return
        }
        openApp.find(command)?.let {
            launchApp(it.groupValues[1])
            return
        }
        log("Không hiểu lệnh")
    }

    private fun normalizePhone(raw: String): String {
        val cleaned = raw.filter { it.isDigit() || it == '+' }
        return when {
            cleaned.startsWith("+84") -> "0" + cleaned.drop(3).removePrefix("0")
            cleaned.startsWith("84") && cleaned.length == 11 -> "0" + cleaned.drop(2)
            else -> cleaned
        }
    }

    private fun saveContact(name: String, rawPhone: String) {
        val cleanName = name.trim()
        val phone = normalizePhone(rawPhone)
        if (phone.count { it.isDigit() } !in 8..15) {
            log("Số điện thoại không hợp lệ: $phone")
            return
        }
        if (!swAutoSave.isChecked) {
            val intent = Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                .putExtra(ContactsContract.Intents.Insert.NAME, cleanName)
                .putExtra(ContactsContract.Intents.Insert.PHONE, phone)
            safeStart(intent, "Mở màn hình thêm liên hệ: $cleanName - $phone")
        } else if (hasPermission(Manifest.permission.WRITE_CONTACTS)) {
            writeContact(cleanName, phone)
        } else {
            pendingContact = cleanName to phone
            contactPermission.launch(Manifest.permission.WRITE_CONTACTS)
        }
    }

    private fun writeContact(name: String, phone: String) {
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, name)
                .build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, phone)
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                .build()
        )
        try {
            contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            Toast.makeText(this, "Đã lưu $name - $phone", Toast.LENGTH_SHORT).show()
            log("Đã lưu danh bạ: $name - $phone")
        } catch (e: Exception) {
            log("Lỗi lưu danh bạ: ${e.message}")
        }
    }

    private fun simplify(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('đ', 'd')
            .filter { it.isLetterOrDigit() }

    private fun launchApp(spoken: String) {
        val key = spoken.trim().lowercase(Locale.ROOT)
        val target = aliases[key] ?: key

        when (target) {
            "settings" -> {
                safeStart(Intent(Settings.ACTION_SETTINGS), "Mở Cài đặt")
                return
            }
            "camera" -> {
                safeStart(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Mở Máy ảnh")
                return
            }
        }

        val query = simplify(target)
        if (query.isEmpty()) {
            log("Thiếu tên app")
            return
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = packageManager.queryIntentActivities(launcher, 0).map {
            it.loadLabel(packageManager).toString() to it.activityInfo.packageName
        }
        val match = apps.firstOrNull { simplify(it.first) == query }
            ?: apps.firstOrNull { simplify(it.first).startsWith(query) }
            ?: apps.firstOrNull { query.length >= 3 && simplify(it.first).contains(query) }

        val intent = match?.let { packageManager.getLaunchIntentForPackage(it.second) }
        if (match == null || intent == null) {
            log("Không tìm thấy app: $spoken")
            return
        }
        safeStart(intent, "Mở ${match.first}")
    }

    private fun safeStart(intent: Intent, message: String) {
        try {
            startActivity(intent)
            log(message)
        } catch (e: ActivityNotFoundException) {
            log("Không có ứng dụng xử lý lệnh này")
        } catch (e: SecurityException) {
            log("Bị hệ thống chặn: ${e.message}")
        }
    }
}
