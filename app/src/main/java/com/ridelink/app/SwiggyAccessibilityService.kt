package com.ridelink.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.PendingIntent
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket

data class SwiggyStageSpec(
    val stage: String,
    val ctaLabel: String,
    val keywords: List<String>
)

object SwiggyActionBridge {
    @Volatile
    var pendingAcceptIntent: PendingIntent? = null

    @Volatile
    var pendingRejectIntent: PendingIntent? = null

    @Volatile
    var activeStageKeywords: List<String> = emptyList()

    fun triggerAccept(context: Context): Boolean {
        val svc = SwiggyAccessibilityService.instance
        val custom = RideLinkPrefs.getAcceptKeywords(context)
        val acceptWords = (custom + listOf("accept order", "accept pickup", "accept")).distinct()
        if (svc != null && svc.triggerMatchingControl(acceptWords)) {
            RideLinkPrefs.log("Swiggy ACCEPT triggered")
            return true
        }
        val pi = pendingAcceptIntent
        if (pi != null) {
            return try {
                pi.send()
                pendingAcceptIntent = null
                pendingRejectIntent = null
                RideLinkPrefs.log("Swiggy ACCEPT triggered via notification")
                true
            } catch (e: Exception) {
                RideLinkPrefs.log("Swiggy Accept intent failed: ${e.message}")
                false
            }
        }
        RideLinkPrefs.log("No Swiggy ACCEPT button active")
        return false
    }

    fun triggerAdvance(context: Context): Boolean {
        val svc = SwiggyAccessibilityService.instance
        val words = activeStageKeywords.ifEmpty {
            SwiggyAccessibilityService.ALL_ADVANCE_KEYWORDS
        }
        if (svc != null && svc.triggerMatchingControl(words)) {
            RideLinkPrefs.log("Swiggy stage action triggered")
            return true
        }
        return triggerAccept(context)
    }

    fun triggerReject(context: Context): Boolean {
        val svc = SwiggyAccessibilityService.instance
        val rejectWords = listOf("reject", "decline", "skip", "deny", "pass", "not now")
        if (svc != null && svc.triggerMatchingControl(rejectWords)) {
            RideLinkPrefs.log("Swiggy REJECT triggered")
            return true
        }
        val pi = pendingRejectIntent
        if (pi != null) {
            return try {
                pi.send()
                pendingAcceptIntent = null
                pendingRejectIntent = null
                RideLinkPrefs.log("Swiggy REJECT triggered via notification")
                true
            } catch (e: Exception) {
                RideLinkPrefs.log("Swiggy Reject intent failed: ${e.message}")
                false
            }
        }
        RideLinkPrefs.log("No Swiggy REJECT button active")
        return false
    }
}

class SwiggyAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SwiggyAccessibilityService? = null

        private const val PKG_SWIGGY_PARTNER = "in.swiggy.deliveryapp"
        private val CALL_UI_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.android.incallui"
        )

        private val REACHED_PICKUP_WORDS = listOf(
            "reached the pickup location",
            "reached pickup location",
            "reached pickup",
            "reached restaurant",
            "reached store",
            "reached location",
            "arrived at store",
            "arrived at restaurant"
        )
        private val PICKED_UP_WORDS = listOf(
            "picked up the order",
            "picked up order",
            "picked up",
            "confirm pickup",
            "mark picked",
            "collect order"
        )
        private val REACHED_CUSTOMER_WORDS = listOf(
            "reached the delivery location",
            "reached delivery location",
            "reached customer location",
            "reached customer",
            "reached drop"
        )
        private val DELIVERED_WORDS = listOf(
            "delivered the order",
            "order delivered",
            "complete delivery",
            "confirm delivery",
            "mark delivered",
            "delivered"
        )

        val ALL_ADVANCE_KEYWORDS =
            REACHED_PICKUP_WORDS + PICKED_UP_WORDS + REACHED_CUSTOMER_WORDS + DELIVERED_WORDS
    }

    private var lastSentSignature = ""
    private var lastSentTimeMs = 0L
    private var lastSentStage: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (lastSentStage == null) return
            if (RideLinkPrefs.getRole(this@SwiggyAccessibilityService) != RideLinkPrefs.ROLE_COMPANION) {
                clearActiveOrderState()
                return
            }
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString()
            if (pkg == PKG_SWIGGY_PARTNER) {
                val texts = ArrayList<String>()
                collectTexts(root, texts)
                if (detectStage(texts) == null) {
                    clearActiveOrderState()
                    return
                }
            } else if (lastSentStage == RideLinkConstants.SWIGGY_STAGE_ACCEPT &&
                !RideLinkNotificationListener.hasActiveSwiggyOrder
            ) {
                // Unaccepted order offer dismissed / left Swiggy without accepting
                clearActiveOrderState()
                return
            }
            mainHandler.postDelayed(this, 3000L)
        }
    }

    fun hasActiveScreenStage(): Boolean {
        if (RideLinkPrefs.getRole(this) != RideLinkPrefs.ROLE_COMPANION) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != PKG_SWIGGY_PARTNER) return false
        val texts = ArrayList<String>()
        collectTexts(root, texts)
        return detectStage(texts) != null
    }

    private fun clearActiveOrderState() {
        mainHandler.removeCallbacks(watchdogRunnable)
        lastSentStage = null
        if (lastSentSignature.isNotEmpty() && lastSentSignature != "IDLE") {
            lastSentSignature = "IDLE"
            SwiggyActionBridge.activeStageKeywords = emptyList()
            CompanionBtService.sendPacket(
                this,
                RideLinkPacket.SwiggyOrder(
                    active = false,
                    restaurant = "",
                    payout = "",
                    distance = "",
                    rawSummary = "",
                    stage = RideLinkConstants.SWIGGY_STAGE_ACCEPT,
                    ctaLabel = "ACCEPT"
                )
            )
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CallController.accessibilityCallControl = { control -> toggleCallScreenControl(control) }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        mainHandler.removeCallbacks(watchdogRunnable)
        CallController.accessibilityCallControl = null
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (RideLinkPrefs.getRole(this) != RideLinkPrefs.ROLE_COMPANION) return
        if (event.packageName?.toString() != PKG_SWIGGY_PARTNER) return
        val root = rootInActiveWindow ?: return

        val texts = ArrayList<String>()
        collectTexts(root, texts)
        if (texts.isEmpty()) return

        val spec = detectStage(texts)
        if (spec == null) {
            clearActiveOrderState()
            return
        }

        SwiggyActionBridge.activeStageKeywords = spec.keywords

        val allStageWords = (RideLinkPrefs.getAcceptKeywords(this) + ALL_ADVANCE_KEYWORDS + listOf("reject", "decline")).map { it.lowercase() }
        val payout = texts.firstOrNull { it.contains("₹") || it.contains("rs", ignoreCase = true) } ?: ""
        val distance = texts.firstOrNull { it.contains("km", ignoreCase = true) } ?: ""
        val titleLine = texts.firstOrNull { line ->
            val lower = line.lowercase()
            line.length in 3..52 &&
                !allStageWords.any { kw -> lower == kw || lower.contains(kw) } &&
                !lower.contains("₹") &&
                !lower.contains("km") &&
                !lower.startsWith("slide ") &&
                !lower.startsWith("swipe ")
        } ?: "Swiggy Delivery"

        val summary = texts.take(5).joinToString(" | ")
        val sig = "${spec.stage}|$titleLine|$payout|$distance"
        val now = System.currentTimeMillis()
        if (sig == lastSentSignature && now - lastSentTimeMs < 3500L) return
        lastSentSignature = sig
        lastSentTimeMs = now
        lastSentStage = spec.stage
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, 3000L)

        CompanionBtService.sendPacket(
            this,
            RideLinkPacket.SwiggyOrder(
                active = true,
                restaurant = titleLine,
                payout = payout,
                distance = distance,
                rawSummary = summary,
                stage = spec.stage,
                ctaLabel = spec.ctaLabel
            )
        )
    }

    private fun detectStage(texts: List<String>): SwiggyStageSpec? {
        val lowers = texts.map { it.lowercase() }
        val acceptWords = (RideLinkPrefs.getAcceptKeywords(this) + listOf("accept order", "accept pickup", "accept")).distinct()

        fun matchesAny(words: List<String>): Boolean =
            lowers.any { line -> words.any { kw -> line == kw || line.contains(kw) } }

        return when {
            matchesAny(acceptWords) -> SwiggyStageSpec(
                stage = RideLinkConstants.SWIGGY_STAGE_ACCEPT,
                ctaLabel = "ACCEPT",
                keywords = acceptWords
            )
            matchesAny(REACHED_PICKUP_WORDS) -> SwiggyStageSpec(
                stage = RideLinkConstants.SWIGGY_STAGE_REACHED_PICKUP,
                ctaLabel = "REACHED PICKUP",
                keywords = REACHED_PICKUP_WORDS
            )
            matchesAny(PICKED_UP_WORDS) -> SwiggyStageSpec(
                stage = RideLinkConstants.SWIGGY_STAGE_PICKED_UP,
                ctaLabel = "PICKED UP",
                keywords = PICKED_UP_WORDS
            )
            matchesAny(REACHED_CUSTOMER_WORDS) -> SwiggyStageSpec(
                stage = RideLinkConstants.SWIGGY_STAGE_REACHED_CUSTOMER,
                ctaLabel = "REACHED DROP",
                keywords = REACHED_CUSTOMER_WORDS
            )
            matchesAny(DELIVERED_WORDS) -> SwiggyStageSpec(
                stage = RideLinkConstants.SWIGGY_STAGE_DELIVERED,
                ctaLabel = "DELIVERED",
                keywords = DELIVERED_WORDS
            )
            else -> null
        }
    }

    override fun onInterrupt() = Unit

    fun triggerMatchingControl(keywords: List<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = ArrayList<AccessibilityNodeInfo>()
        collectMatchingNodes(root, keywords, matches)
        if (matches.isEmpty()) return false

        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val target = matches.maxByOrNull { node ->
            val r = Rect()
            node.getBoundsInScreen(r)
            r.centerY()
        } ?: matches.first()

        val targetBounds = Rect()
        target.getBoundsInScreen(targetBounds)
        val label = (target.text?.toString() ?: target.contentDescription?.toString() ?: "").lowercase()
        val looksLikeSlider = "slide" in label || "swipe" in label ||
            target.className?.toString()?.contains("SeekBar", ignoreCase = true) == true

        if (!looksLikeSlider && clickNodeOrAncestor(target, screenH)) {
            return true
        }

        return performHorizontalSlide(target, targetBounds)
    }

    private fun clickNodeOrAncestor(target: AccessibilityNodeInfo, screenH: Int): Boolean {
        var current: AccessibilityNodeInfo? = target
        while (current != null) {
            if (current.isClickable) {
                val cr = Rect()
                current.getBoundsInScreen(cr)
                if (cr.height() < (screenH * 0.70f) && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
        }
        return false
    }

    private fun findCallRoot(): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (active != null && active.packageName?.toString() in CALL_UI_PACKAGES) {
            return active
        }
        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        } ?: return null
        return windowList.firstOrNull { win ->
            win.root?.packageName?.toString() in CALL_UI_PACKAGES
        }?.root
    }

    /**
     * Toggles Mute or Speaker on a visible Dialer/WhatsApp call window when unlocked.
     * Returns the estimated new active state, or null if no call screen is currently interactive.
     */
    fun toggleCallScreenControl(control: String): Boolean? {
        if (RideLinkPrefs.getRole(this) != RideLinkPrefs.ROLE_COMPANION) return null
        val root = findCallRoot() ?: return null
        val keywords = when (control) {
            "mute" -> listOf("unmute", "mute", "microphone")
            "speaker" -> listOf("turn off speaker", "speaker off", "speaker", "audio", "bluetooth", "earpiece")
            else -> return null
        }
        val matches = ArrayList<AccessibilityNodeInfo>()
        collectMatchingNodes(root, keywords, matches)
        val candidate = matches.firstOrNull { node ->
            val label = nodeLabel(node)
            label.length <= 32 && "chat" !in label && "group" !in label && "notification" !in label
        } ?: return null

        val label = nodeLabel(candidate)
        val wasActive = when (control) {
            "mute" -> "unmute" in label || candidate.isSelected || candidate.isChecked
            "speaker" -> "turn off speaker" in label ||
                "speaker off" in label ||
                ("speaker" in label && (candidate.isSelected || candidate.isChecked))
            else -> false
        }
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        if (!clickNodeOrAncestor(candidate, screenH)) return null
        val nextActive = !wasActive

        // If speaker/audio button opens a route chooser sheet (e.g. Speaker vs Bluetooth), select target after 240ms
        if (control == "speaker" && ("audio" in label || "bluetooth" in label || "speaker" in label)) {
            mainHandler.postDelayed({
                selectRouteSheetOption(wantSpeaker = nextActive, screenH = screenH)
            }, 240L)
        }
        return nextActive
    }

    private fun selectRouteSheetOption(wantSpeaker: Boolean, screenH: Int) {
        val root = findCallRoot() ?: return
        val targets = if (wantSpeaker) {
            listOf("speaker")
        } else {
            listOf("bluetooth", "headset", "buds", "earpiece", "phone")
        }
        val matches = ArrayList<AccessibilityNodeInfo>()
        collectMatchingNodes(root, targets, matches)
        // Route chooser sheet rows are typically clean single labels like "Speaker" / "Bluetooth" / "Phone"
        val sheetItem = matches.firstOrNull { node ->
            val label = nodeLabel(node)
            val parentClass = node.parent?.className?.toString().orEmpty()
            val nodeClass = node.className?.toString().orEmpty()
            label.length <= 28 &&
                "turn on" !in label &&
                "turn off" !in label &&
                (parentClass.contains("RecyclerView", ignoreCase = true) ||
                    parentClass.contains("ListView", ignoreCase = true) ||
                    nodeClass.contains("CheckedTextView", ignoreCase = true) ||
                    nodeClass.contains("RadioButton", ignoreCase = true))
        }
        if (sheetItem != null) {
            clickNodeOrAncestor(sheetItem, screenH)
        }
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String =
        (node.text?.toString() ?: node.contentDescription?.toString() ?: "")
            .trim()
            .lowercase()

    private fun performHorizontalSlide(node: AccessibilityNodeInfo, fallbackRect: Rect): Boolean {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        var trackRect = Rect(fallbackRect)
        var cur: AccessibilityNodeInfo? = node
        repeat(4) {
            val r = Rect()
            cur?.getBoundsInScreen(r)
            if (r.width() > trackRect.width() && r.height() in 40..360) {
                trackRect = r
            }
            cur = cur?.parent
        }
        val y = trackRect.centerY().toFloat().coerceIn(80f, resources.displayMetrics.heightPixels - 40f)
        val startX = (trackRect.left + (trackRect.width() * 0.14f)).coerceIn(48f, screenW * 0.35f)
        val endX = (trackRect.right - (trackRect.width() * 0.08f)).coerceAtLeast(screenW * 0.85f)
            .coerceAtMost(screenW - 32f)

        val path = Path().apply {
            moveTo(startX, y)
            lineTo(endX, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 420L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun collectTexts(
        node: AccessibilityNodeInfo,
        out: MutableList<String>
    ) {
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            out.add(text)
        }
        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty() && desc != text) {
            out.add(desc)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectTexts(child, out)
        }
    }

    private fun collectMatchingNodes(
        node: AccessibilityNodeInfo,
        keywords: List<String>,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "")
            .trim()
            .lowercase()
        if (label.isNotEmpty() && keywords.any { label == it || label.contains(it) }) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMatchingNodes(child, keywords, out)
        }
    }
}
