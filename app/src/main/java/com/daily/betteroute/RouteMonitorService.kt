package com.daily.betteroute

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class RouteMonitorService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private var toggleBubble: TextView? = null
    private var bannerContainer: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val removeBannerRunnable = Runnable { removeBanner() }

    private var isMonitoringActive = true
    private var lastScanTime = 0L
    private val scanThrottleMs = 450L

    private var lastAlertTime = 0L
    private val alertCooldownMs = 3000L
    private val offerDedupeWindowMs = 45 * 60 * 1000L // Remember each alerted offer for 45 minutes

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                MainActivity.ACTION_START_MONITOR -> startMonitoringAndShowOverlay()
                MainActivity.ACTION_STOP_MONITOR -> stopMonitoringAndHideOverlay()
                MainActivity.ACTION_REFRESH_OVERLAY -> updateBubbleKeepScreenFlag()
            }
        }
    }

    data class TextNodeInfo(
        val text: String,
        val top: Int
    )

    data class OfferMatch(
        val uniqueKey: String,
        val isVipPriority: Boolean,
        val vipReason: String,
        val store: String,
        val dropoffCity: String,
        val windowText: String,
        val payDisplay: String,
        val estimatedPay: Double,
        val itemCount: Int,
        val distanceText: String,
        val score: Double,
        val cardBounds: Rect
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val filter = IntentFilter().apply {
            addAction(MainActivity.ACTION_START_MONITOR)
            addAction(MainActivity.ACTION_STOP_MONITOR)
            addAction(MainActivity.ACTION_REFRESH_OVERLAY)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(controlReceiver, filter)
        }

        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("service_running", true)) {
            startMonitoringAndShowOverlay()
        } else {
            isMonitoringActive = false
        }
    }

    private fun startMonitoringAndShowOverlay() {
        isMonitoringActive = true
        if (toggleBubble == null) {
            setupFloatingBubble()
        } else {
            toggleBubble?.text = "● ON"
            toggleBubble?.background = createRoundBackground("#16A34A", 50f)
            toggleBubble?.alpha = 0.65f
            updateBubbleKeepScreenFlag()
        }
    }

    private fun stopMonitoringAndHideOverlay() {
        isMonitoringActive = false
        removeBanner()
        toggleBubble?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
            toggleBubble = null
        }
    }

    private fun updateBubbleKeepScreenFlag() {
        val bubble = toggleBubble ?: return
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val keepScreen = prefs.getBoolean("keep_screen_on", false) && isMonitoringActive

        val params = bubble.layoutParams as? WindowManager.LayoutParams ?: return
        if (keepScreen) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        try {
            windowManager.updateViewLayout(bubble, params)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingBubble() {
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        val keepScreen = prefs.getBoolean("keep_screen_on", false)

        val bubble = TextView(this).apply {
            text = "● ON"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            alpha = 0.65f
            setPadding(22, 12, 22, 12)
            background = createRoundBackground("#16A34A", 50f)
        }

        var windowFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (keepScreen) {
            windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            windowFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 18
            y = 140
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var isLongPressTriggered = false

        val dimBubbleRunnable = Runnable { bubble.alpha = 0.65f }

        val longPressStopRunnable = Runnable {
            if (!isDragging) {
                isLongPressTriggered = true
                getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("service_running", false).apply()
                stopMonitoringAndHideOverlay()
                Toast.makeText(this, "■ Monitoring stopped", Toast.LENGTH_SHORT).show()
            }
        }

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bubble.alpha = 1.0f
                    mainHandler.removeCallbacks(dimBubbleRunnable)
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    isLongPressTriggered = false
                    mainHandler.postDelayed(longPressStopRunnable, 1000L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressStopRunnable)
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager.updateViewLayout(bubble, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressStopRunnable)
                    if (!isDragging && !isLongPressTriggered) {
                        isMonitoringActive = !isMonitoringActive
                        if (isMonitoringActive) {
                            bubble.text = "● ON"
                            bubble.background = createRoundBackground("#16A34A", 50f)
                        } else {
                            removeBanner()
                            bubble.text = "❚❚ OFF"
                            bubble.background = createRoundBackground("#64748B", 50f)
                        }
                        updateBubbleKeepScreenFlag()
                    }
                    mainHandler.postDelayed(dimBubbleRunnable, 2000L)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressStopRunnable)
                    mainHandler.postDelayed(dimBubbleRunnable, 2000L)
                    true
                }
                else -> false
            }
        }

        toggleBubble = bubble
        windowManager.addView(bubble, params)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isMonitoringActive) return
        val pkg = event?.packageName?.toString() ?: return
        if (!pkg.contains("shipt", ignoreCase = true)) return

        val now = System.currentTimeMillis()
        if (now - lastScanTime < scanThrottleMs) return
        lastScanTime = now

        val rootNode = rootInActiveWindow ?: return
        if (isInsideActiveOrderOrDetailScreen(rootNode)) return

        parseOfferNodes(rootNode)
    }

    private fun isInsideActiveOrderOrDetailScreen(rootNode: AccessibilityNodeInfo): Boolean {
        val indicatorWords = listOf(
            "Head to Store", "Start Shopping",
            "Scan Barcode", "Found Item", "Process Order"
        )
        return containsAnyKeyword(rootNode, indicatorWords, depth = 0)
    }

    private fun containsAnyKeyword(node: AccessibilityNodeInfo?, keywords: List<String>, depth: Int): Boolean {
        if (node == null || depth > 8) return false
        val text = node.text?.toString()
        if (!text.isNullOrEmpty()) {
            for (kw in keywords) {
                if (text.contains(kw, ignoreCase = true)) return true
            }
        }
        for (i in 0 until node.childCount) {
            if (containsAnyKeyword(node.getChild(i), keywords, depth + 1)) return true
        }
        return false
    }

    private fun parseOfferNodes(rootNode: AccessibilityNodeInfo) {
        val prefs = getSharedPreferences("RoutePrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("service_running", true)) return

        val allowedStores = (prefs.getString("allowed_stores", "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val allowedHourRanges = parseTimeRanges(prefs.getString("time_ranges", "9-18") ?: "")
        if (allowedHourRanges.isEmpty()) return

        val minPay = prefs.getFloat("min_pay", 0f).toDouble()

        val blacklistKeywords = (prefs.getString("blacklist_keywords", "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val vipWhitelist = (prefs.getString("vip_whitelist", "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val preferredPriority = prefs.getBoolean("preferred_priority", true)
        val ignoreUrgent = prefs.getBoolean("ignore_urgent", false)

        val allScreenTexts = mutableListOf<TextNodeInfo>()
        collectTextWithPosition(rootNode, allScreenTexts)

        val cardNodes = mutableListOf<AccessibilityNodeInfo>()
        val seenBounds = mutableSetOf<String>()
        findOfferCards(rootNode, cardNodes, seenBounds)

        val validMatches = mutableListOf<OfferMatch>()
        for (cardNode in cardNodes) {
            val match = evaluateCard(
                cardNode, allScreenTexts, allowedStores, allowedHourRanges,
                minPay, blacklistKeywords, vipWhitelist, preferredPriority, ignoreUrgent
            )
            if (match != null) validMatches.add(match)
        }

        // Filter out any offer that has already been alerted within the last 45 minutes
        val unseenOffers = validMatches
            .distinctBy { it.uniqueKey }
            .filter { !hasAlreadyAlertedOffer(prefs, it.uniqueKey) }
            .sortedByDescending { it.score }
            .take(3)

        if (unseenOffers.isNotEmpty()) {
            triggerAlert(prefs, unseenOffers)
        }
    }

    private fun hasAlreadyAlertedOffer(prefs: android.content.SharedPreferences, uniqueKey: String): Boolean {
        val now = System.currentTimeMillis()
        val raw = prefs.getString("seen_offer_keys", "{}") ?: "{}"
        return try {
            val json = JSONObject(raw)
            val timestamp = json.optLong(uniqueKey, 0L)
            timestamp > 0L && (now - timestamp) < offerDedupeWindowMs
        } catch (_: Exception) {
            false
        }
    }

    private fun markOffersAsAlerted(prefs: android.content.SharedPreferences, offers: List<OfferMatch>) {
        val now = System.currentTimeMillis()
        try {
            val raw = prefs.getString("seen_offer_keys", "{}") ?: "{}"
            val oldJson = JSONObject(raw)
            val cleanedJson = JSONObject()

            val keys = oldJson.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ts = oldJson.optLong(k, 0L)
                if (now - ts < offerDedupeWindowMs) {
                    cleanedJson.put(k, ts)
                }
            }
            for (offer in offers) {
                cleanedJson.put(offer.uniqueKey, now)
            }
            prefs.edit().putString("seen_offer_keys", cleanedJson.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun findOfferCards(
        node: AccessibilityNodeInfo?,
        outCards: MutableList<AccessibilityNodeInfo>,
        seenBounds: MutableSet<String>
    ) {
        if (node == null) return
        val text = node.text?.toString()?.trim() ?: ""
        val timeRegex = Regex("""(\d{1,2})(?::\d{2})?\s*(AM|PM)\s*[-–—]\s*\d{1,2}(?::\d{2})?\s*(?:AM|PM)|(?:by|at)\s*(\d{1,2})(?::\d{2})?\s*(AM|PM)""", RegexOption.IGNORE_CASE)

        if (text.isNotEmpty() && timeRegex.containsMatchIn(text)) {
            var candidate: AccessibilityNodeInfo? = node
            var bestCard: AccessibilityNodeInfo? = null
            var hops = 0
            while (candidate != null && hops < 6) {
                val r = Rect()
                candidate.getBoundsInScreen(r)
                if (r.height() in 180..950 && r.width() > 400) {
                    bestCard = candidate
                    if (candidate.isClickable) break
                }
                candidate = candidate.parent
                hops++
            }
            if (bestCard != null) {
                val bounds = Rect()
                bestCard.getBoundsInScreen(bounds)
                val key = "${bounds.left}_${bounds.top}_${bounds.right}_${bounds.bottom}"
                if (seenBounds.add(key)) {
                    outCards.add(bestCard)
                }
            }
        }

        for (i in 0 until node.childCount) {
            findOfferCards(node.getChild(i), outCards, seenBounds)
        }
    }

    private fun parseTimeRanges(raw: String): List<IntRange> {
        val result = mutableListOf<IntRange>()
        for (part in raw.split(",")) {
            val bounds = part.trim().split("-")
            if (bounds.size == 2) {
                val start = bounds[0].trim().toIntOrNull()
                val end = bounds[1].trim().toIntOrNull()
                if (start != null && end != null && start < end) {
                    result.add(start until end)
                }
            }
        }
        return result
    }

    private fun collectTextWithPosition(node: AccessibilityNodeInfo?, list: MutableList<TextNodeInfo>) {
        if (node == null) return
        val rect = Rect()
        node.getBoundsInScreen(rect)

        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            list.add(TextNodeInfo(it, rect.top))
        }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            list.add(TextNodeInfo(it, rect.top))
        }

        for (i in 0 until node.childCount) {
            collectTextWithPosition(node.getChild(i), list)
        }
    }

    private fun evaluateCard(
        cardNode: AccessibilityNodeInfo,
        allScreenTexts: List<TextNodeInfo>,
        allowedStores: List<String>,
        allowedHourRanges: List<IntRange>,
        minPay: Double,
        blacklistKeywords: List<String>,
        vipWhitelist: List<String>,
        preferredPriority: Boolean,
        ignoreUrgent: Boolean
    ): OfferMatch? {
        val rawNodes = mutableListOf<TextNodeInfo>()
        collectTextWithPosition(cardNode, rawNodes)
        if (rawNodes.isEmpty()) return null

        val cardBounds = Rect()
        cardNode.getBoundsInScreen(cardBounds)

        val zoneHeader = allScreenTexts
            .filter { it.top in (cardBounds.top - 220)..cardBounds.top }
            .filter { item ->
                val t = item.text
                t.length in 3..35 &&
                !t.contains("Open metro", ignoreCase = true) &&
                !t.contains("Featured", ignoreCase = true) &&
                !t.contains("Update schedule", ignoreCase = true) &&
                t.all { it.isLetter() || it == ' ' || it == '-' || it == '.' }
            }
            .maxByOrNull { it.top }?.text ?: ""

        if (blacklistKeywords.isNotEmpty()) {
            for (item in rawNodes) {
                for (badWord in blacklistKeywords) {
                    val pattern = Regex("""\b${Regex.escape(badWord)}\b""", RegexOption.IGNORE_CASE)
                    if (pattern.containsMatchIn(item.text)) return null
                }
            }
        }

        val sortedNodes = rawNodes.sortedBy { it.top }

        var isPreferred = false
        var matchedVipWord = ""

        for (item in sortedNodes) {
            if (preferredPriority && item.text.contains("Preferred", ignoreCase = true)) {
                isPreferred = true
            }
            if (vipWhitelist.isNotEmpty() && matchedVipWord.isEmpty()) {
                val foundVip = vipWhitelist.firstOrNull { vip -> item.text.contains(vip, ignoreCase = true) }
                if (foundVip != null) matchedVipWord = foundVip
            }
        }

        val isVipHit = isPreferred || matchedVipWord.isNotEmpty()
        val vipReason = when {
            isPreferred && matchedVipWord.isNotEmpty() -> "👑 Preferred + ⭐ $matchedVipWord"
            isPreferred -> "👑 PREFERRED"
            matchedVipWord.isNotEmpty() -> "⭐ VIP: $matchedVipWord"
            else -> ""
        }

        var matchedStore = ""
        var deliveryStartHour: Int? = null
        var windowDisplay = ""

        val rangeRegex = Regex("""(\d{1,2})(?::\d{2})?\s*(AM|PM)\s*[-–—]\s*\d{1,2}(?::\d{2})?\s*(?:AM|PM)""", RegexOption.IGNORE_CASE)
        val singleTimeRegex = Regex("""(?:by|at)\s*(\d{1,2})(?::\d{2})?\s*(AM|PM)""", RegexOption.IGNORE_CASE)

        for (item in sortedNodes) {
            val text = item.text
            if (allowedStores.isNotEmpty() && matchedStore.isEmpty()) {
                val foundStore = allowedStores.firstOrNull { store -> text.contains(store, ignoreCase = true) }
                if (foundStore != null) matchedStore = foundStore
            }
            if (deliveryStartHour == null) {
                val match = rangeRegex.find(text) ?: singleTimeRegex.find(text)
                if (match != null) {
                    windowDisplay = match.value
                    val rawHour = match.groupValues[1].toIntOrNull() ?: 0
                    val amPm = match.groupValues[2].uppercase()
                    deliveryStartHour = when {
                        amPm == "PM" && rawHour < 12 -> rawHour + 12
                        amPm == "AM" && rawHour == 12 -> 0
                        else -> rawHour
                    }
                }
            }
        }

        val hour = deliveryStartHour ?: return null

        if (ignoreUrgent) {
            val nowCal = Calendar.getInstance()
            val currentHour = nowCal.get(Calendar.HOUR_OF_DAY)
            val nextHour = (currentHour + 1) % 24
            if (hour == currentHour || hour == nextHour) return null
        }

        if (allowedHourRanges.none { range -> hour in range }) return null

        val detectedStoreLine = sortedNodes.firstOrNull { item ->
            val t = item.text
            !t.startsWith("$") &&
            !t.contains("Shop & deliver", ignoreCase = true) &&
            !t.contains("Deliver ", ignoreCase = true) &&
            !t.contains("items", ignoreCase = true) &&
            !t.contains("Prepaid", ignoreCase = true) &&
            !t.contains("Promo", ignoreCase = true) &&
            !Regex("""^\d+(\.\d+)?\s*mi$""", RegexOption.IGNORE_CASE).matches(t)
        }?.text ?: "Target Store"

        val displayStore = detectedStoreLine.ifEmpty { matchedStore.ifEmpty { "Target Store" } }

        val detectedDropoff = sortedNodes.lastOrNull { item ->
            Regex(""",\s*[A-Z]{2}\b""").containsMatchIn(item.text)
        }?.text?.trim() ?: zoneHeader

        var estimatedPay = 0.0
        var payDisplay = ""
        var itemCount = 0
        var distanceText = ""
        var isPromo = false

        val payRegex = Regex("""\$(\d+(?:\.\d{1,2})?)""")
        val bundleItemRegex = Regex("""(\d+)\s*\+\s*(\d+)\s*total\s*items?""", RegexOption.IGNORE_CASE)
        val itemRegex = Regex("""(\d+)\s*(?:total\s*)?items?\b""", RegexOption.IGNORE_CASE)
        val distRegex = Regex("""\b(\d+(?:\.\d+)?\s*mi)\b""", RegexOption.IGNORE_CASE)

        for (item in sortedNodes) {
            val text = item.text
            if (text.contains("Promo", ignoreCase = true)) isPromo = true
            if (estimatedPay == 0.0) {
                payRegex.find(text)?.let { m ->
                    val amount = m.groupValues[1].toDoubleOrNull() ?: 0.0
                    if (amount > 0.0) {
                        estimatedPay = amount
                        payDisplay = m.value
                    }
                }
            }
            if (itemCount == 0) {
                val bundleMatch = bundleItemRegex.find(text)
                if (bundleMatch != null) {
                    val a = bundleMatch.groupValues[1].toIntOrNull() ?: 0
                    val b = bundleMatch.groupValues[2].toIntOrNull() ?: 0
                    itemCount = a + b
                } else {
                    itemRegex.find(text)?.let { m ->
                        itemCount = m.groupValues[1].toIntOrNull() ?: 0
                    }
                }
            }
            if (distanceText.isEmpty()) {
                distRegex.find(text)?.let { m ->
                    distanceText = m.groupValues[1]
                }
            }
        }

        if (!isVipHit && minPay > 0.0 && estimatedPay < minPay) {
            return null
        }

        if (!isVipHit && allowedStores.isNotEmpty() && matchedStore.isEmpty()) return null

        var score = 0.0
        if (isVipHit) score += 1000.0
        score += estimatedPay * 10.0
        if (isPromo) score += 50.0
        score -= itemCount * 0.5

        val uniqueKey = "${displayStore.lowercase()}_${payDisplay}_${windowDisplay.lowercase()}_${itemCount}_${distanceText.lowercase()}"

        return OfferMatch(
            uniqueKey = uniqueKey,
            isVipPriority = isVipHit,
            vipReason = vipReason,
            store = displayStore,
            dropoffCity = detectedDropoff,
            windowText = windowDisplay,
            payDisplay = payDisplay,
            estimatedPay = estimatedPay,
            itemCount = itemCount,
            distanceText = distanceText,
            score = score,
            cardBounds = cardBounds
        )
    }

    private fun triggerAlert(prefs: android.content.SharedPreferences, topOffers: List<OfferMatch>) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastAlertTime < alertCooldownMs) return
        lastAlertTime = currentTime

        markOffersAsAlerted(prefs, topOffers)
        saveAlertToHistory(prefs, topOffers.first())

        val hasAnyVip = topOffers.any { it.isVipPriority }
        showTopOffersBanner(topOffers)
        playAlertSound(hasAnyVip)
        triggerAlertVibration(hasAnyVip)
    }

    private fun saveAlertToHistory(prefs: android.content.SharedPreferences, bestOffer: OfferMatch) {
        try {
            val timeStr = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
            val vipPrefix = if (bestOffer.isVipPriority) "👑 " else ""
            val payStr = bestOffer.payDisplay.ifEmpty { "$?" }
            val metaParts = mutableListOf<String>()
            if (bestOffer.itemCount > 0) metaParts.add("${bestOffer.itemCount} items")
            if (bestOffer.distanceText.isNotEmpty()) metaParts.add(bestOffer.distanceText)
            if (bestOffer.dropoffCity.isNotEmpty()) metaParts.add(bestOffer.dropoffCity)
            val metaStr = if (metaParts.isNotEmpty()) " • ${metaParts.joinToString(" • ")}" else ""

            val newLine = "• [$timeStr] $vipPrefix$payStr | ${bestOffer.store} (${bestOffer.windowText})$metaStr"

            val existing = prefs.getString("alert_history", "") ?: ""
            val lines = if (existing.isEmpty()) mutableListOf() else existing.split("\n").toMutableList()
            lines.add(0, newLine)
            val trimmed = lines.take(20).joinToString("\n")

            prefs.edit().putString("alert_history", trimmed).apply()
        } catch (_: Exception) {
        }
    }

    private fun showTopOffersBanner(topOffers: List<OfferMatch>) {
        mainHandler.post {
            removeBanner()

            val hasAnyVip = topOffers.any { it.isVipPriority }
            val durationMs = if (hasAnyVip) 8000L else 7000L

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 16, 24, 16)
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(26, 14, 26, 14)
                background = createRoundBackground("#0F172A", 24f)
            }

            val headerTitle = TextView(this).apply {
                text = "🎯 ${topOffers.size} New Match${if (topOffers.size > 1) "es" else ""} (Tap card to claim)"
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val closeBtn = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(20, 4, 8, 4)
                setOnClickListener { removeBanner() }
            }

            headerRow.addView(headerTitle)
            headerRow.addView(closeBtn)
            container.addView(headerRow)

            topOffers.forEachIndexed { index, offer ->
                val rank = index + 1
                val cardBgColor = if (offer.isVipPriority) "#D97706" else "#DC2626"

                val vipTag = if (offer.isVipPriority) "${offer.vipReason} • " else ""
                val payTag = if (offer.payDisplay.isNotEmpty()) offer.payDisplay else ""
                val itemTag = if (offer.itemCount > 0) " • ${offer.itemCount} items" else ""
                val distTag = if (offer.distanceText.isNotEmpty()) " • ${offer.distanceText}" else ""
                val destTag = if (offer.dropoffCity.isNotEmpty()) " ➔ ${offer.dropoffCity}" else ""

                val cardRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = createRoundBackground(cardBgColor, 24f)
                    setPadding(24, 18, 20, 18)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10 }
                }

                val infoView = TextView(this).apply {
                    text = "#$rank  $vipTag$payTag$itemTag$distTag\n🏪 ${offer.store}$destTag  •  ⏰ ${offer.windowText}"
                    setTextColor(Color.WHITE)
                    textSize = if (rank == 1) 14.5f else 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setLineSpacing(6f, 1.1f)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

                    setOnClickListener {
                        removeBanner()
                        openTargetOrderClaimPage(offer.cardBounds)
                    }
                }

                val mapBtn = TextView(this).apply {
                    text = "🗺️\nMap"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(20, 12, 20, 12)
                    background = createRoundBackground("#33000000", 16f)

                    setOnClickListener {
                        removeBanner()
                        val target = offer.dropoffCity.ifEmpty { offer.store }
                        openGoogleMapsRoute(target)
                    }
                }

                cardRow.addView(infoView)
                cardRow.addView(mapBtn)
                container.addView(cardRow)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 85
            }

            bannerContainer = container
            windowManager.addView(container, params)
            mainHandler.postDelayed(removeBannerRunnable, durationMs)
        }
    }

    private fun openGoogleMapsRoute(destination: String) {
        try {
            val encodedDest = Uri.encode(destination)
            val gmmIntentUri = Uri.parse("google.navigation:q=$encodedDest")
            val mapIntent = Intent(Intent.ACTION_VIEW, gmmIntentUri).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapIntent)
        } catch (_: Exception) {
            Toast.makeText(this, "Google Maps not found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openTargetOrderClaimPage(cardBounds: Rect) {
        val currentPackage = rootInActiveWindow?.packageName?.toString()
        val isShipt = currentPackage != null && currentPackage.contains("shipt", ignoreCase = true)

        if (!isShipt) {
            val launchIntent = packageManager.getLaunchIntentForPackage("com.shipt.shopper")
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
            }
            return
        }

        if (!cardBounds.isEmpty && cardBounds.centerX() > 0 && cardBounds.centerY() > 0) {
            tapScreenCoordinate(cardBounds.centerX().toFloat(), cardBounds.centerY().toFloat())
        }
    }

    private fun tapScreenCoordinate(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 50L))
                .build()
            dispatchGesture(gesture, null, null)
        }
    }

    private fun removeBanner() {
        mainHandler.removeCallbacks(removeBannerRunnable)
        bannerContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
            bannerContainer = null
        }
    }

    private fun createRoundBackground(hexColor: String, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = radius
        }
    }

    private fun playAlertSound(isVip: Boolean) {
        try {
            val soundType = if (isVip) RingtoneManager.TYPE_ALARM else RingtoneManager.TYPE_NOTIFICATION
            val uri = RingtoneManager.getDefaultUri(soundType)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ringtone.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            }
            ringtone.play()
            if (isVip) {
                mainHandler.postDelayed({ if (ringtone.isPlaying) ringtone.stop() }, 1800L)
            }
        } catch (_: Exception) {
        }
    }

    private fun triggerAlertVibration(isVip: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }

            val pattern = if (isVip) {
                longArrayOf(0, 400, 120, 400, 120, 400, 120, 600, 120, 600)
            } else {
                longArrayOf(0, 300, 150, 300, 150, 500)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(controlReceiver)
        } catch (_: Exception) {
        }
        stopMonitoringAndHideOverlay()
    }

    override fun onInterrupt() {}
}
