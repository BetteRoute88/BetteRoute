package com.daily.betteroute

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_START_MONITOR = "com.daily.betteroute.ACTION_START_MONITOR"
        const val ACTION_STOP_MONITOR = "com.daily.betteroute.ACTION_STOP_MONITOR"
        const val ACTION_REFRESH_OVERLAY = "com.daily.betteroute.ACTION_REFRESH_OVERLAY"
    }

    private lateinit var statusIndicator: TextView
    private lateinit var historyTextView: TextView
    private lateinit var storeChipsContainer: LinearLayout

    private lateinit var hoursInput: EditText
    private lateinit var minPayInput: EditText
    private lateinit var preferredCheck: CheckBox
    private lateinit var ignoreUrgentCheck: CheckBox
    private lateinit var keepScreenCheck: CheckBox

    private val storeList = mutableListOf<String>()

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val lang = prefs.getString("app_lang", "en") ?: "en"
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val currentLang = prefs.getString("app_lang", "en") ?: "en"

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            isFillViewport = true
        }

        val mainContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 48)
        }

        // --- TOP BAR: App Title + 3-Dot Language Menu ---
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 4, 4, 16)
        }
        val appTitle = TextView(this).apply {
            text = "BetteRoute"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val menuBtn = TextView(this).apply {
            text = "⋮"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#334155"))
            background = createPillDrawable("#E2E8F0", 24f)
            setPadding(24, 6, 24, 8)
            setOnClickListener { anchor ->
                val popup = PopupMenu(this@MainActivity, anchor)
                popup.menu.add(0, 1, 0, if (currentLang == "en") "✓ English" else "English")
                popup.menu.add(0, 2, 1, if (currentLang == "zh") "✓ 中文" else "中文")
                popup.menu.add(0, 3, 2, if (currentLang == "es") "✓ Español" else "Español")
                popup.setOnMenuItemClickListener { item ->
                    val chosen = when (item.itemId) {
                        1 -> "en"
                        2 -> "zh"
                        3 -> "es"
                        else -> currentLang
                    }
                    if (chosen != currentLang) {
                        prefs.edit().putString("app_lang", chosen).apply()
                        recreate()
                    }
                    true
                }
                popup.show()
            }
        }
        topBar.addView(appTitle)
        topBar.addView(menuBtn)
        mainContainer.addView(topBar)

        // --- CARD 1: Service Status & Controls ---
        val statusCard = createCardContainer()
        statusIndicator = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(16, 14, 16, 14)
            background = createPillDrawable("#DCFCE7", 16f)
        }
        statusCard.addView(statusIndicator)

        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        }
        val startBtn = createActionButton("▶ Start", "#16A34A").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 8
            }
            setOnClickListener {
                prefs.edit().putBoolean("service_running", true).apply()
                sendBroadcast(Intent(ACTION_START_MONITOR).setPackage(packageName))
                updateStatusBanner()
                Toast.makeText(this@MainActivity, "Monitoring active", Toast.LENGTH_SHORT).show()
            }
        }
        val stopBtn = createActionButton("■ Stop", "#DC2626").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 8
            }
            setOnClickListener {
                prefs.edit().putBoolean("service_running", false).apply()
                sendBroadcast(Intent(ACTION_STOP_MONITOR).setPackage(packageName))
                updateStatusBanner()
                Toast.makeText(this@MainActivity, "Monitoring paused", Toast.LENGTH_SHORT).show()
            }
        }
        val accBtn = createActionButton("⚙ Accessibility", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        controlRow.addView(startBtn)
        controlRow.addView(stopBtn)
        controlRow.addView(accBtn)
        statusCard.addView(controlRow)
        mainContainer.addView(statusCard)

        // --- CARD 2: Filter Rules ---
        val rulesCard = createCardContainer()
        rulesCard.addView(createSectionHeader("Filter Rules", "Configure stores, delivery hours, and payout threshold"))

        // Stores
        val storeLabel = createFieldLabel("Pickup Stores (leave empty for all)")
        rulesCard.addView(storeLabel)
        storeChipsContainer = createChipFlowRow(rulesCard)
        rulesCard.addView(createAddInputRow("e.g. Target - Bay Shore") { value ->
            if (!storeList.any { it.equals(value, true) }) {
                storeList.add(value)
                saveChipLists()
                renderAllChips()
            }
        })

        // Two-column row for Hours & Min Pay
        val gridRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        }

        val hoursCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply {
                rightMargin = 10
            }
        }
        hoursCol.addView(createFieldLabel("Delivery Hours (24h)", topSpace = 0))
        hoursInput = createStyledInput("9-12, 12-18", InputType.TYPE_CLASS_TEXT).apply {
            setText(prefs.getString("time_ranges", "9-21"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6 }
        }
        hoursCol.addView(hoursInput)

        val payCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f)
        }
        payCol.addView(createFieldLabel("Min Pay ($)", topSpace = 0))
        minPayInput = createStyledInput("0", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply {
            setText(prefs.getFloat("min_pay", 0f).toString())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6 }
        }
        payCol.addView(minPayInput)

        gridRow.addView(hoursCol)
        gridRow.addView(payCol)
        rulesCard.addView(gridRow)

        preferredCheck = createStyledCheckBox("Priority alert for Preferred Members", prefs.getBoolean("preferred_priority", true))
        ignoreUrgentCheck = createStyledCheckBox("Skip orders starting within 1 hour", prefs.getBoolean("ignore_urgent", false))
        keepScreenCheck = createStyledCheckBox("Keep screen awake while monitoring", prefs.getBoolean("keep_screen_on", false))

        rulesCard.addView(preferredCheck)
        rulesCard.addView(ignoreUrgentCheck)
        rulesCard.addView(keepScreenCheck)

        val saveBtn = createActionButton("Save Rules", "#2563EB").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
            setOnClickListener { saveAllRules() }
        }
        rulesCard.addView(saveBtn)
        mainContainer.addView(rulesCard)

        // --- CARD 3: Detailed Alert History ---
        val historyCard = createCardContainer()
        val histHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val histTitle = TextView(this).apply {
            text = "Alert History"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val copyBtn = TextView(this).apply {
            text = "Backup"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#334155"))
            background = createPillDrawable("#E2E8F0", 14f)
            setPadding(16, 7, 16, 7)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 8 }
            setOnClickListener { copyBackupToClipboard() }
        }
        val restoreBtn = TextView(this).apply {
            text = "Restore"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#334155"))
            background = createPillDrawable("#E2E8F0", 14f)
            setPadding(16, 7, 16, 7)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 8 }
            setOnClickListener { restoreBackupFromClipboard() }
        }
        val clearHistBtn = TextView(this).apply {
            text = "Clear"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#DC2626"))
            background = createPillDrawable("#FEE2E2", 14f)
            setPadding(16, 7, 16, 7)
            setOnClickListener {
                prefs.edit()
                    .remove("alert_history")
                    .remove("seen_offer_keys")
                    .apply()
                refreshHistoryView()
                Toast.makeText(this@MainActivity, "History & duplicate cache cleared", Toast.LENGTH_SHORT).show()
            }
        }
        histHeaderRow.addView(histTitle)
        histHeaderRow.addView(copyBtn)
        histHeaderRow.addView(restoreBtn)
        histHeaderRow.addView(clearHistBtn)
        historyCard.addView(histHeaderRow)

        historyTextView = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(6f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        }
        historyCard.addView(historyTextView)
        mainContainer.addView(historyCard)

        rootScroll.addView(mainContainer)
        setContentView(rootScroll)

        loadListsFromPrefs()
        renderAllChips()
        updateStatusBanner()
        refreshHistoryView()

        AppUpdater.checkForUpdates(this)
    }

    override fun onResume() {
        super.onResume()
        updateStatusBanner()
        refreshHistoryView()
    }

    private fun createCardContainer(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createPillDrawable("#FFFFFF", 20f)
            setPadding(22, 20, 22, 20)
            elevation = 2f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14 }
        }
    }

    private fun createSectionHeader(title: String, subtitle: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#0F172A"))
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                textSize = 11f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, 2, 0, 0)
            })
        }
    }

    private fun createFieldLabel(text: String, topSpace: Int = 12): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#334155"))
            if (topSpace > 0) {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = topSpace }
            }
        }
    }

    private fun createStyledInput(hintText: String, type: Int): EditText {
        return EditText(this).apply {
            hint = hintText
            inputType = type
            textSize = 12.5f
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            background = createOutlinedBox("#F8FAFC", "#CBD5E1", 14f)
            setPadding(18, 13, 18, 13)
        }
    }

    private fun createStyledCheckBox(label: String, checked: Boolean): CheckBox {
        return CheckBox(this).apply {
            text = label
            isChecked = checked
            textSize = 12f
            setTextColor(Color.parseColor("#1E293B"))
            setPadding(8, 8, 4, 8)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 4 }
        }
    }

    private fun createActionButton(label: String, hexColor: String): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = createPillDrawable(hexColor, 14f)
            minimumHeight = 0
            minHeight = 0
            setPadding(14, 14, 14, 14)
        }
    }

    private fun createChipFlowRow(parent: LinearLayout): LinearLayout {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6 }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        scroll.addView(row)
        parent.addView(scroll)
        return row
    }

    private fun createAddInputRow(hintText: String, onAdd: (String) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6 }
        }
        val input = EditText(this).apply {
            hint = hintText
            textSize = 12.5f
            singleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            background = createOutlinedBox("#F8FAFC", "#CBD5E1", 14f)
            setPadding(18, 13, 18, 13)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 8
            }
        }
        val addBtn = TextView(this).apply {
            text = "+ Add"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = createPillDrawable("#0F172A", 14f)
            setPadding(20, 14, 20, 14)
            setOnClickListener {
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    onAdd(text)
                    input.setText("")
                }
            }
        }
        row.addView(input)
        row.addView(addBtn)
        return row
    }

    private fun createPillDrawable(hexColor: String, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = radius
        }
    }

    private fun createOutlinedBox(fillHex: String, strokeHex: String, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
            cornerRadius = radius
        }
    }

    private fun loadListsFromPrefs() {
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        storeList.clear()
        storeList.addAll((prefs.getString("allowed_stores", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() })
    }

    private fun saveChipLists() {
        getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE).edit()
            .putString("allowed_stores", storeList.joinToString(", "))
            .apply()
    }

    private fun renderAllChips() {
        storeChipsContainer.removeAllViews()
        storeList.forEach { item ->
            val chip = TextView(this).apply {
                text = "$item  ✕"
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#1E40AF"))
                background = createPillDrawable("#DBEAFE", 24f)
                setPadding(16, 8, 16, 8)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = 8 }
                setOnClickListener {
                    storeList.remove(item)
                    saveChipLists()
                    renderAllChips()
                }
            }
            storeChipsContainer.addView(chip)
        }
    }

    private fun saveAllRules() {
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val hours = hoursInput.text.toString().trim().ifEmpty { "9-21" }
        val minPay = minPayInput.text.toString().trim().toFloatOrNull() ?: 0f

        prefs.edit()
            .putString("time_ranges", hours)
            .putFloat("min_pay", minPay)
            .putBoolean("preferred_priority", preferredCheck.isChecked)
            .putBoolean("ignore_urgent", ignoreUrgentCheck.isChecked)
            .putBoolean("keep_screen_on", keepScreenCheck.isChecked)
            .apply()

        sendBroadcast(Intent(ACTION_REFRESH_OVERLAY).setPackage(packageName))
        Toast.makeText(this, "Rules saved", Toast.LENGTH_SHORT).show()
    }

    private fun updateStatusBanner() {
        val enabled = isAccessibilityServiceEnabled()
        val running = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE).getBoolean("service_running", true)
        when {
            !enabled -> {
                statusIndicator.text = "⚠ Accessibility Permission Needed"
                statusIndicator.setTextColor(Color.parseColor("#991B1B"))
                statusIndicator.background = createPillDrawable("#FEE2E2", 16f)
            }
            running -> {
                statusIndicator.text = "● Monitoring Active"
                statusIndicator.setTextColor(Color.parseColor("#166534"))
                statusIndicator.background = createPillDrawable("#DCFCE7", 16f)
            }
            else -> {
                statusIndicator.text = "■ Monitoring Paused"
                statusIndicator.setTextColor(Color.parseColor("#334155"))
                statusIndicator.background = createPillDrawable("#E2E8F0", 16f)
            }
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, RouteMonitorService::class.java).flattenToString()
        val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun refreshHistoryView() {
        val history = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE).getString("alert_history", "") ?: ""
        historyTextView.text = if (history.isEmpty()) "No matching offers logged yet." else history
    }

    private fun copyBackupToClipboard() {
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val json = JSONObject().apply {
            put("stores", prefs.getString("allowed_stores", ""))
            put("hours", prefs.getString("time_ranges", "9-21"))
            put("min_pay", prefs.getFloat("min_pay", 0f))
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("BetteRouteBackup", json.toString()))
        Toast.makeText(this, "Backup copied", Toast.LENGTH_SHORT).show()
    }

    private fun restoreBackupFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val raw = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: return
        try {
            val json = JSONObject(raw)
            val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("allowed_stores", json.optString("stores", ""))
                .putString("time_ranges", json.optString("hours", "9-21"))
                .putFloat("min_pay", json.optDouble("min_pay", 0.0).toFloat())
                .apply()

            loadListsFromPrefs()
            renderAllChips()
            hoursInput.setText(prefs.getString("time_ranges", "9-21"))
            minPayInput.setText(prefs.getFloat("min_pay", 0f).toString())
            Toast.makeText(this, "Backup restored", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Invalid backup data", Toast.LENGTH_SHORT).show()
        }
    }
}
