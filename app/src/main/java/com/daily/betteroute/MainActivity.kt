package com.daily.betteroute

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_START_MONITOR = "com.daily.betteroute.START_MONITOR"
        const val ACTION_STOP_MONITOR = "com.daily.betteroute.STOP_MONITOR"
        const val ACTION_REFRESH_OVERLAY = "com.daily.betteroute.REFRESH_OVERLAY"
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var tvServiceStatus: TextView
    private lateinit var btnStartMonitor: Button
    private lateinit var btnStopMonitor: Button
    private lateinit var tvHistoryLog: TextView

    private lateinit var chipGroupVip: ChipGroup
    private lateinit var chipGroupBlacklist: ChipGroup
    private lateinit var chipGroupStores: ChipGroup

    private lateinit var etTimeRanges: EditText
    private lateinit var etMinPay: EditText
    private lateinit var cbPreferredPriority: CheckBox
    private lateinit var cbIgnoreUrgent: CheckBox
    private lateinit var cbKeepScreenOn: CheckBox

    private val vipList = mutableListOf<String>()
    private val blacklist = mutableListOf<String>()
    private val storeList = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)

        findViewById<Button>(R.id.btnLangZh).setOnClickListener {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("zh"))
        }
        findViewById<Button>(R.id.btnLangEn).setOnClickListener {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en"))
        }
        findViewById<Button>(R.id.btnLangEs).setOnClickListener {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("es"))
        }

        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        btnStartMonitor = findViewById(R.id.btnStartMonitor)
        btnStopMonitor = findViewById(R.id.btnStopMonitor)
        tvHistoryLog = findViewById(R.id.tvHistoryLog)

        btnStartMonitor.setOnClickListener {
            if (!isAccessibilityServiceEnabled()) {
                Toast.makeText(this, getString(R.string.status_no_perm), Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            prefs.edit().putBoolean("service_running", true).apply()
            sendBroadcast(Intent(ACTION_START_MONITOR).setPackage(packageName))
            updateStatusDisplay()
        }

        btnStopMonitor.setOnClickListener {
            prefs.edit().putBoolean("service_running", false).apply()
            sendBroadcast(Intent(ACTION_STOP_MONITOR).setPackage(packageName))
            updateStatusDisplay()
        }

        chipGroupVip = findViewById(R.id.chipGroupVip)
        setupTagManager("vip_whitelist", vipList, findViewById(R.id.etInputVip), findViewById(R.id.btnAddVip), chipGroupVip, "#FEF7E0", "#B06000")

        chipGroupBlacklist = findViewById(R.id.chipGroupBlacklist)
        setupTagManager("blacklist_keywords", blacklist, findViewById(R.id.etInputBlacklist), findViewById(R.id.btnAddBlacklist), chipGroupBlacklist, "#FCE8E6", "#C5221F")

        chipGroupStores = findViewById(R.id.chipGroupStores)
        setupTagManager("allowed_stores", storeList, findViewById(R.id.etInputStore), findViewById(R.id.btnAddStore), chipGroupStores, "#E8EAED", "#3C4043")

        etTimeRanges = findViewById(R.id.etTimeRanges)
        etMinPay = findViewById(R.id.etMinPay)
        cbPreferredPriority = findViewById(R.id.cbPreferredPriority)
        cbIgnoreUrgent = findViewById(R.id.cbIgnoreUrgent)
        cbKeepScreenOn = findViewById(R.id.cbKeepScreenOn)

        etTimeRanges.setText(prefs.getString("time_ranges", "9-12, 16-19"))
        val savedMinPay = prefs.getFloat("min_pay", 0f)
        etMinPay.setText(if (savedMinPay > 0f) savedMinPay.toString() else "")
        cbPreferredPriority.isChecked = prefs.getBoolean("preferred_priority", true)
        cbIgnoreUrgent.isChecked = prefs.getBoolean("ignore_urgent", false)
        cbKeepScreenOn.isChecked = prefs.getBoolean("keep_screen_on", false)

        setupPresetSlot(findViewById(R.id.btnPreset1), 1)
        setupPresetSlot(findViewById(R.id.btnPreset2), 2)
        setupPresetSlot(findViewById(R.id.btnPreset3), 3)

        cbPreferredPriority.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("preferred_priority", isChecked).apply()
        }

        cbIgnoreUrgent.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("ignore_urgent", isChecked).apply()
        }

        cbKeepScreenOn.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("keep_screen_on", isChecked).apply()
            sendBroadcast(Intent(ACTION_REFRESH_OVERLAY).setPackage(packageName))
        }

        findViewById<Button>(R.id.btnSaveTimeAndSwitch).setOnClickListener {
            val timeRanges = etTimeRanges.text.toString().trim()
            val isValidFormat = Regex("""\d{1,2}\s*-\s*\d{1,2}""").containsMatchIn(timeRanges)
            if (!isValidFormat) {
                Toast.makeText(this, "Format: 9-12, 16-19", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val minPayVal = etMinPay.text.toString().trim().toFloatOrNull() ?: 0f
            prefs.edit()
                .putString("time_ranges", timeRanges)
                .putFloat("min_pay", minPayVal)
                .apply()
            Toast.makeText(this, "Saved! Time: $timeRanges, Min Pay: $${minPayVal}", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnExportBackup).setOnClickListener {
            val jsonStr = buildCurrentConfigJson().toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("BetteRouteConfig", jsonStr))
            Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnImportBackup).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (clipText.isNullOrEmpty()) return@setOnClickListener
            if (applyConfigFromJson(clipText)) {
                Toast.makeText(this, "Restored!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Invalid JSON format", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnClearHistory).setOnClickListener {
            prefs.edit().remove("alert_history").apply()
            refreshHistoryDisplay()
        }

        val pInfo = packageManager.getPackageInfo(packageName, 0)
        val currentVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pInfo.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            pInfo.versionCode
        }
        AppUpdater.showWhatsNewIfUpdated(this, currentVersionCode)
        AppUpdater.checkForUpdate(this, currentVersionCode, silent = true)
    }

    override fun onResume() {
        super.onResume()
        updateStatusDisplay()
        refreshHistoryDisplay()
    }

    private fun setupPresetSlot(button: Button, slotIndex: Int) {
        val key = "preset_slot_$slotIndex"
        button.setOnClickListener {
            val savedJson = prefs.getString(key, null)
            if (savedJson.isNullOrEmpty()) {
                Toast.makeText(this, "Preset $slotIndex is empty. Long-press to save current rules into it.", Toast.LENGTH_LONG).show()
            } else if (applyConfigFromJson(savedJson)) {
                Toast.makeText(this, "✅ Loaded Preset $slotIndex", Toast.LENGTH_SHORT).show()
            }
        }

        button.setOnLongClickListener {
            val currentJson = buildCurrentConfigJson().toString()
            prefs.edit().putString(key, currentJson).apply()
            Toast.makeText(this, "💾 Saved current rules to Preset $slotIndex!", Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun buildCurrentConfigJson(): JSONObject {
        val minPayVal = etMinPay.text.toString().trim().toDoubleOrNull() ?: 0.0
        return JSONObject().apply {
            put("allowed_stores", storeList.joinToString(", "))
            put("time_ranges", etTimeRanges.text.toString().trim())
            put("min_pay", minPayVal)
            put("blacklist_keywords", blacklist.joinToString(", "))
            put("vip_whitelist", vipList.joinToString(", "))
            put("preferred_priority", cbPreferredPriority.isChecked)
            put("ignore_urgent", cbIgnoreUrgent.isChecked)
            put("keep_screen_on", cbKeepScreenOn.isChecked)
        }
    }

    private fun applyConfigFromJson(jsonStr: String): Boolean {
        return try {
            val json = JSONObject(jsonStr)
            val storesStr = json.optString("allowed_stores", "")
            val rangesStr = json.optString("time_ranges", "9-12, 16-19")
            val minPayVal = json.optDouble("min_pay", 0.0).toFloat()
            val blacklistStr = json.optString("blacklist_keywords", "")
            val vipStr = json.optString("vip_whitelist", "")
            val preferred = json.optBoolean("preferred_priority", true)
            val ignoreUrgent = json.optBoolean("ignore_urgent", false)
            val keepScreen = json.optBoolean("keep_screen_on", false)

            prefs.edit().apply {
                putString("allowed_stores", storesStr)
                putString("time_ranges", rangesStr)
                putFloat("min_pay", minPayVal)
                putString("blacklist_keywords", blacklistStr)
                putString("vip_whitelist", vipStr)
                putBoolean("preferred_priority", preferred)
                putBoolean("ignore_urgent", ignoreUrgent)
                putBoolean("keep_screen_on", keepScreen)
                apply()
            }

            etTimeRanges.setText(rangesStr)
            etMinPay.setText(if (minPayVal > 0f) minPayVal.toString() else "")
            cbPreferredPriority.isChecked = preferred
            cbIgnoreUrgent.isChecked = ignoreUrgent
            cbKeepScreenOn.isChecked = keepScreen

            reloadTagGroup("vip_whitelist", vipList, chipGroupVip, "#FEF7E0", "#B06000")
            reloadTagGroup("blacklist_keywords", blacklist, chipGroupBlacklist, "#FCE8E6", "#C5221F")
            reloadTagGroup("allowed_stores", storeList, chipGroupStores, "#E8EAED", "#3C4043")

            sendBroadcast(Intent(ACTION_REFRESH_OVERLAY).setPackage(packageName))
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun refreshHistoryDisplay() {
        val rawHistory = prefs.getString("alert_history", "") ?: ""
        tvHistoryLog.text = rawHistory.ifEmpty { getString(R.string.history_empty) }
    }

    private fun updateStatusDisplay() {
        val hasPermission = isAccessibilityServiceEnabled()
        val isRunning = prefs.getBoolean("service_running", true)

        if (!hasPermission) {
            tvServiceStatus.text = getString(R.string.status_no_perm)
            tvServiceStatus.setTextColor(Color.parseColor("#E37400"))
            btnStartMonitor.isEnabled = true
            btnStopMonitor.isEnabled = false
        } else if (isRunning) {
            tvServiceStatus.text = getString(R.string.status_running)
            tvServiceStatus.setTextColor(Color.parseColor("#1E8E3E"))
            btnStartMonitor.isEnabled = false
            btnStopMonitor.isEnabled = true
        } else {
            tvServiceStatus.text = getString(R.string.status_stopped)
            tvServiceStatus.setTextColor(Color.parseColor("#D93025"))
            btnStartMonitor.isEnabled = true
            btnStopMonitor.isEnabled = false
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = "$packageName/${RouteMonitorService::class.java.canonicalName}"
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun setupTagManager(
        prefKey: String,
        targetList: MutableList<String>,
        editText: EditText,
        addButton: Button,
        chipGroup: ChipGroup,
        chipBgHex: String,
        chipTextHex: String
    ) {
        reloadTagGroup(prefKey, targetList, chipGroup, chipBgHex, chipTextHex)

        addButton.setOnClickListener {
            val rawInput = editText.text.toString().trim()
            if (rawInput.isEmpty()) return@setOnClickListener

            val newItems = rawInput.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            var addedCount = 0

            for (item in newItems) {
                if (targetList.none { it.equals(item, ignoreCase = true) }) {
                    targetList.add(item)
                    addChipToView(item, prefKey, targetList, chipGroup, chipBgHex, chipTextHex)
                    addedCount++
                }
            }

            if (addedCount > 0) {
                saveListToPrefs(prefKey, targetList)
                editText.text.clear()
            }
        }
    }

    private fun reloadTagGroup(
        prefKey: String,
        targetList: MutableList<String>,
        chipGroup: ChipGroup,
        chipBgHex: String,
        chipTextHex: String
    ) {
        targetList.clear()
        chipGroup.removeAllViews()

        val savedRaw = prefs.getString(prefKey, "") ?: ""
        val items = savedRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        for (item in items) {
            targetList.add(item)
            addChipToView(item, prefKey, targetList, chipGroup, chipBgHex, chipTextHex)
        }
    }

    private fun addChipToView(
        label: String,
        prefKey: String,
        targetList: MutableList<String>,
        chipGroup: ChipGroup,
        chipBgHex: String,
        chipTextHex: String
    ) {
        val chip = Chip(this).apply {
            text = label
            isCloseIconVisible = true
            chipBackgroundColor = ColorStateList.valueOf(Color.parseColor(chipBgHex))
            setTextColor(Color.parseColor(chipTextHex))
            closeIconTint = ColorStateList.valueOf(Color.parseColor(chipTextHex))

            setOnCloseIconClickListener {
                targetList.remove(label)
                chipGroup.removeView(this)
                saveListToPrefs(prefKey, targetList)
            }
        }
        chipGroup.addView(chip)
    }

    private fun saveListToPrefs(prefKey: String, list: List<String>) {
        prefs.edit().putString(prefKey, list.joinToString(", ")).apply()
    }
}
