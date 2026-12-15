package com.example.momoguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuardToolsActivity : AppCompatActivity() {

    private val permissionRequestCode = 1001
    private val endCallPermissionRequestCode = 1002
    private val permissions = arrayOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CONTACTS
    )
    private var updatingPrototypeSwitches = false

    private lateinit var analyzer: MomoGuardAnalyzer
    private lateinit var tvStatus: TextView
    private lateinit var tvModelStatus: TextView
    private lateinit var tvPhonePermission: TextView
    private lateinit var tvContactsPermission: TextView
    private lateinit var etMessage: EditText
    private lateinit var etNumber: EditText
    private lateinit var btnAnalyze: Button
    private lateinit var resultPanel: LinearLayout
    private lateinit var tvRiskLabel: TextView
    private lateinit var tvRiskScore: TextView
    private lateinit var tvRiskTags: TextView
    private lateinit var tvRiskAdvice: TextView
    private lateinit var tvHistoryEmpty: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var btnClearHistory: Button
    private lateinit var switchDecisionPoint: androidx.appcompat.widget.SwitchCompat
    private lateinit var tvUsageAccessStatus: TextView
    private lateinit var btnGrantUsageAccess: Button
    private lateinit var btnPreviewDecisionPoint: Button
    private lateinit var switchPilotSafeConfirm: androidx.appcompat.widget.SwitchCompat
    private lateinit var tvEndCallStatus: TextView
    private lateinit var btnGrantEndCall: Button
    private lateinit var historyPrefs: SharedPreferences
    private val historyDateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guard_tools)

        analyzer = MomoGuardAnalyzer(applicationContext)
        historyPrefs = getSharedPreferences("momoguard_history", MODE_PRIVATE)
        bindViews()
        bindActions()
        renderPermissionState()
        renderPrototypeState()
        renderHistory()
        checkAndRequestPermissions()
        warmUpModel()
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        renderPermissionState()
        renderPrototypeState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        analyzer.close()
        super.onDestroy()
    }

    private fun bindViews() {
        tvStatus = findViewById(R.id.tvStatus)
        tvModelStatus = findViewById(R.id.tvModelStatus)
        tvPhonePermission = findViewById(R.id.tvPhonePermission)
        tvContactsPermission = findViewById(R.id.tvContactsPermission)
        etMessage = findViewById(R.id.etMessage)
        etNumber = findViewById(R.id.etDemoNumber)
        btnAnalyze = findViewById(R.id.btnAnalyze)
        resultPanel = findViewById(R.id.resultPanel)
        tvRiskLabel = findViewById(R.id.tvRiskLabel)
        tvRiskScore = findViewById(R.id.tvRiskScore)
        tvRiskTags = findViewById(R.id.tvRiskTags)
        tvRiskAdvice = findViewById(R.id.tvRiskAdvice)
        tvHistoryEmpty = findViewById(R.id.tvHistoryEmpty)
        historyList = findViewById(R.id.historyList)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        switchDecisionPoint = findViewById(R.id.switchDecisionPoint)
        tvUsageAccessStatus = findViewById(R.id.tvUsageAccessStatus)
        btnGrantUsageAccess = findViewById(R.id.btnGrantUsageAccess)
        btnPreviewDecisionPoint = findViewById(R.id.btnPreviewDecisionPoint)
        switchPilotSafeConfirm = findViewById(R.id.switchPilotSafeConfirm)
        tvEndCallStatus = findViewById(R.id.tvEndCallStatus)
        btnGrantEndCall = findViewById(R.id.btnGrantEndCall)
    }

    private fun bindActions() {
        findViewById<Button>(R.id.btnDemoUnknown).setOnClickListener {
            val number = etNumber.text.toString().ifBlank { "0550000000" }
            openPopup(number, mode = "demo_unknown", analysisText = scamSample)
        }

        findViewById<Button>(R.id.btnDemoKnown).setOnClickListener {
            val number = etNumber.text.toString().ifBlank { "0551111111" }
            openPopup(number, mode = "demo_known", analysisText = safeSample)
        }

        findViewById<Button>(R.id.btnDemoInCallSidebar).setOnClickListener {
            val number = etNumber.text.toString().ifBlank { "+233 24 000 0000" }
            startActivity(
                Intent(this, CallSessionActivity::class.java).apply {
                    putExtra(CallSessionActivity.EXTRA_DEMO_MODE, true)
                    putExtra(CallSessionActivity.EXTRA_DEMO_NUMBER, number)
                    putExtra(CallSessionActivity.EXTRA_DEMO_SCORE, 82)
                    putExtra(CallSessionActivity.EXTRA_DEMO_LABEL, RiskLabel.Danger.name)
                }
            )
        }

        findViewById<Button>(R.id.btnDemoFloatingOverlay).setOnClickListener {
            if (!GuardOverlayService.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                startActivity(GuardOverlayService.overlayPermissionIntent(this))
                return@setOnClickListener
            }
            val number = etNumber.text.toString().ifBlank { "+233 24 000 0000" }
            GuardOverlayService.showCallAlert(
                context = this,
                number = number,
                displayName = number,
                knownContact = false,
                label = RiskLabel.Danger,
                score = 82,
                title = ScamType.PinOrOtpRequest.headline(twi = false),
                detail = ScamType.PinOrOtpRequest.rule(twi = false),
                showBanner = true,
                scamType = ScamType.PinOrOtpRequest
            )
            Toast.makeText(this, R.string.overlay_started_toast, Toast.LENGTH_LONG).show()
        }

        switchDecisionPoint.setOnCheckedChangeListener { _, isChecked ->
            if (updatingPrototypeSwitches) return@setOnCheckedChangeListener
            if (isChecked && !DecisionPointMonitor.hasAnyMonitorPermission(this)) {
                GuardPreferences.setDecisionPointEnabled(this, false)
                updatingPrototypeSwitches = true
                switchDecisionPoint.isChecked = false
                updatingPrototypeSwitches = false
                Toast.makeText(
                    this,
                    "Enable Accessibility or Usage Access first for opt-in Decision-Point protection.",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(GuardDecisionAccessibilityService.accessibilitySettingsIntent())
                return@setOnCheckedChangeListener
            }
            GuardPreferences.setDecisionPointEnabled(this, isChecked)
            renderPrototypeState()
        }

        btnGrantUsageAccess.setOnClickListener {
            startActivity(GuardDecisionAccessibilityService.accessibilitySettingsIntent())
        }

        btnPreviewDecisionPoint.setOnClickListener {
            if (!GuardOverlayService.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                startActivity(GuardOverlayService.overlayPermissionIntent(this))
                return@setOnClickListener
            }
            GuardOverlayService.showDecisionPointPreview(this, ScamType.PinOrOtpRequest)
            moveTaskToBack(true)
        }

        switchPilotSafeConfirm.setOnCheckedChangeListener { _, isChecked ->
            if (updatingPrototypeSwitches) return@setOnCheckedChangeListener
            GuardPreferences.setShowSafeCallConfirmationForPilot(this, isChecked)
        }

        btnGrantEndCall.setOnClickListener {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE),
                    endCallPermissionRequestCode
                )
            } else {
                Toast.makeText(this, "Android 9+ is needed for automatic hang-up; dialer fallback is active.", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnSampleScam).setOnClickListener {
            etMessage.setText(scamSample)
            etMessage.setSelection(etMessage.text?.length ?: 0)
        }

        findViewById<Button>(R.id.btnSampleSafe).setOnClickListener {
            etMessage.setText(safeSample)
            etMessage.setSelection(etMessage.text?.length ?: 0)
        }

        btnAnalyze.setOnClickListener {
            analyzeCurrentText()
        }

        btnClearHistory.setOnClickListener {
            historyPrefs.edit().remove(historyKey).apply()
            renderHistory()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val prefill = when {
            intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)
            }
            else -> intent?.getStringExtra("prefill_message")
        } ?: return

        if (prefill.isBlank()) return
        etMessage.setText(prefill)
        etMessage.setSelection(prefill.length)
        analyzeCurrentText()
    }

    private fun warmUpModel() {
        tvModelStatus.text = "TinyBERT INT8 warming up"
        tvModelStatus.setBackgroundResource(R.drawable.bg_pill_neutral)
        tvModelStatus.setTextColor(color(R.color.guard_primary_dark))

        Thread {
            val status = analyzer.warmUp()
            runOnUiThread {
                tvModelStatus.text = status.title
                tvModelStatus.setBackgroundResource(
                    if (status.ready) R.drawable.bg_pill_safe else R.drawable.bg_pill_danger
                )
                tvModelStatus.setTextColor(
                    color(if (status.ready) R.color.guard_safe else R.color.guard_danger)
                )
                if (!status.ready) {
                    renderModelError(status.detail)
                }
            }
        }.start()
    }

    private fun analyzeCurrentText() {
        val text = etMessage.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Paste a message or transcript first.", Toast.LENGTH_SHORT).show()
            return
        }

        btnAnalyze.isEnabled = false
        btnAnalyze.text = "Analyzing..."
        resultPanel.setBackgroundResource(R.drawable.bg_input_panel)
        tvRiskLabel.text = "Running local model"
        tvRiskScore.text = "TinyBERT is checking fraud probability on this device."
        tvRiskTags.text = "No network request is made."

        Thread {
            val outcome = runCatching { analyzer.analyze(text) }
            runOnUiThread {
                btnAnalyze.isEnabled = true
                btnAnalyze.text = "Analyze risk"
                outcome
                    .onSuccess(::renderAnalysis)
                    .onFailure { renderModelError(it.message ?: "Unable to analyze this text.") }
            }
        }.start()
    }

    private fun renderAnalysis(analysis: FraudAnalysis) {
        val riskColor = when (analysis.label) {
            RiskLabel.Safe -> R.color.guard_safe
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Danger -> R.color.guard_danger
        }
        val riskBackground = when (analysis.label) {
            RiskLabel.Safe -> R.drawable.bg_result_safe
            RiskLabel.Watch -> R.drawable.bg_result_warning
            RiskLabel.Danger -> R.drawable.bg_result_danger
        }

        resultPanel.visibility = View.VISIBLE
        resultPanel.setBackgroundResource(riskBackground)
        tvRiskLabel.text = if (analysis.scamType != ScamType.None) {
            "${analysis.label.displayName} · ${analysis.scamType.label(twi = false)}"
        } else {
            analysis.label.displayName
        }
        tvRiskLabel.setTextColor(color(riskColor))
        tvRiskScore.text = if (analysis.scamType != ScamType.None) {
            "Twi: ${analysis.scamType.label(twi = true)} · cleaned text · ${analysis.latencyMs} ms"
        } else {
            "Cleaned text checked · model ${analysis.source} · ${analysis.latencyMs} ms"
        }
        tvRiskTags.text = analysis.tags.joinToString(separator = "\n") { "- $it" }
        tvRiskAdvice.text = safetyAdviceFor(analysis)
        saveHistory(analysis)
    }

    private fun renderModelError(message: String) {
        resultPanel.setBackgroundResource(R.drawable.bg_result_danger)
        tvRiskLabel.text = "Model needs attention"
        tvRiskLabel.setTextColor(color(R.color.guard_danger))
        tvRiskScore.text = message
        tvRiskTags.text = "- Check the packaged ONNX model and vocab assets\n- Rebuild before deployment"
        tvRiskAdvice.text = "Use the call shield and manual safety playbook until the model loads successfully."
    }

    private fun openPopup(number: String, mode: String, analysisText: String) {
        val intent = Intent(this, CallPopupActivity::class.java).apply {
            putExtra("phone_number", number)
            putExtra("mode", mode)
            putExtra("analysis_text", analysisText)
        }
        startActivity(intent)
    }

    private fun checkAndRequestPermissions() {
        val toRequest = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

        if (toRequest.isNotEmpty()) {
            tvStatus.text = "Grant phone and contacts access to enable call shielding."
            ActivityCompat.requestPermissions(this, toRequest, permissionRequestCode)
        } else {
            tvStatus.text = "Call shield ready. Unknown callers will open the MoMoGuard check screen."
        }
    }

    private fun renderPermissionState() {
        renderPermissionBadge(
            view = tvPhonePermission,
            granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED,
            grantedText = "Phone ready",
            missingText = "Phone needed"
        )
        renderPermissionBadge(
            view = tvContactsPermission,
            granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
            grantedText = "Contacts ready",
            missingText = "Contacts needed"
        )
    }

    private fun renderPermissionBadge(
        view: TextView,
        granted: Boolean,
        grantedText: String,
        missingText: String
    ) {
        view.text = if (granted) grantedText else missingText
        view.setBackgroundResource(if (granted) R.drawable.bg_pill_safe else R.drawable.bg_pill_warning)
        view.setTextColor(color(if (granted) R.color.guard_safe else R.color.guard_warning))
    }

    private fun renderPrototypeState() {
        val accessibilityGranted = GuardDecisionAccessibilityService.isEnabled(this)
        val usageGranted = DecisionPointMonitor.hasUsageStatsAccess(this)
        val anyMonitorGranted = accessibilityGranted || usageGranted
        val decisionEnabled = GuardPreferences.isDecisionPointEnabled(this) && anyMonitorGranted
        val pilotSafeConfirm = GuardPreferences.showSafeCallConfirmationForPilot(this)
        val endCallGranted = OneTapCallbackHelper.hasEndCallPermission(this)

        updatingPrototypeSwitches = true
        switchDecisionPoint.isChecked = decisionEnabled
        switchPilotSafeConfirm.isChecked = pilotSafeConfirm
        updatingPrototypeSwitches = false

        val monitorLabel = when {
            accessibilityGranted -> getString(R.string.prototype_accessibility_ready)
            usageGranted -> getString(R.string.prototype_usage_access_ready)
            else -> getString(R.string.prototype_usage_access_needed)
        }
        renderPermissionBadge(
            view = tvUsageAccessStatus,
            granted = anyMonitorGranted,
            grantedText = monitorLabel,
            missingText = getString(R.string.prototype_usage_access_needed)
        )
        renderPermissionBadge(
            view = tvEndCallStatus,
            granted = endCallGranted,
            grantedText = getString(R.string.prototype_end_call_ready),
            missingText = getString(R.string.prototype_end_call_needed)
        )
    }

    private fun saveHistory(analysis: FraudAnalysis) {
        val item = ScanHistoryItem(
            timestamp = System.currentTimeMillis(),
            label = analysis.label,
            score = analysis.score,
            snippet = analysis.input.replace(Regex("\\s+"), " ").take(110),
            scamType = analysis.scamType
        )
        val history = loadHistory().toMutableList()
        history.removeAll { it.snippet == item.snippet }
        history.add(0, item)

        val json = JSONArray()
        history.take(maxHistoryItems).forEach { entry ->
            json.put(
                JSONObject()
                    .put("timestamp", entry.timestamp)
                    .put("label", entry.label.name)
                    .put("score", entry.score)
                    .put("snippet", entry.snippet)
                    .put("scam_type", entry.scamType.name)
            )
        }
        historyPrefs.edit().putString(historyKey, json.toString()).apply()
        renderHistory()
    }

    private fun loadHistory(): List<ScanHistoryItem> {
        val raw = historyPrefs.getString(historyKey, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val label = runCatching {
                    RiskLabel.valueOf(item.optString("label", RiskLabel.Watch.name))
                }.getOrDefault(RiskLabel.Watch)
                val scamType = ScamType.fromNameOrNull(item.optString("scam_type")) ?: ScamType.None
                add(
                    ScanHistoryItem(
                        timestamp = item.optLong("timestamp"),
                        label = label,
                        score = item.optInt("score"),
                        snippet = item.optString("snippet"),
                        scamType = scamType
                    )
                )
            }
        }
    }

    private fun renderHistory() {
        val history = loadHistory()
        historyList.removeAllViews()
        tvHistoryEmpty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
        btnClearHistory.isEnabled = history.isNotEmpty()
        btnClearHistory.alpha = if (history.isNotEmpty()) 1f else 0.45f

        history.forEach { item ->
            historyList.addView(createHistoryRow(item))
        }
    }

    private fun createHistoryRow(item: ScanHistoryItem): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundResource(
                when (item.label) {
                    RiskLabel.Safe -> R.drawable.bg_result_safe
                    RiskLabel.Watch -> R.drawable.bg_result_warning
                    RiskLabel.Danger -> R.drawable.bg_result_danger
                }
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        val scamLabel = item.scamType.label(twi = false)
        val dateText = historyDateFormat.format(Date(item.timestamp))
        val headline = TextView(this).apply {
            text = if (scamLabel.isNotBlank() && item.label != RiskLabel.Safe) {
                "${item.label.displayName} · $scamLabel · $dateText"
            } else {
                "${item.label.displayName} · $dateText"
            }
            setTextColor(
                color(
                    when (item.label) {
                        RiskLabel.Safe -> R.color.guard_safe
                        RiskLabel.Watch -> R.color.guard_warning
                        RiskLabel.Danger -> R.color.guard_danger
                    }
                )
            )
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        val snippet = TextView(this).apply {
            text = item.snippet
            setTextColor(color(R.color.guard_text_muted))
            textSize = 13f
            setPadding(0, dp(5), 0, 0)
        }

        row.addView(headline)
        row.addView(snippet)
        return row
    }

    private fun safetyAdviceFor(analysis: FraudAnalysis): String {
        return when (analysis.label) {
            RiskLabel.Danger -> "Recommended move: stop the conversation, do not share any code, and verify through your provider or a trusted saved contact."
            RiskLabel.Watch -> "Recommended move: pause before acting, call back using a saved number, and confirm the request through an official channel."
            RiskLabel.Safe -> "Recommended move: no strong fraud pattern was detected, but keep PINs, OTPs, and account reset codes private."
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == permissionRequestCode) {
            renderPermissionState()
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                tvStatus.text = "Call shield ready. Unknown callers will open the MoMoGuard check screen."
            } else {
                tvStatus.text = "Protection is limited until phone and contacts permissions are granted."
                Toast.makeText(
                    this,
                    "MoMoGuard needs phone and contacts permissions for call shielding.",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else if (requestCode == endCallPermissionRequestCode) {
            renderPrototypeState()
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val historyKey = "scan_history"
        const val maxHistoryItems = 6
        const val scamSample = "urgent: your momo account is locked. send your pin or otp now to reverse a wrong transfer."
        const val safeSample = "hi ama, i sent the groceries money. call me when you get home."
    }

    private data class ScanHistoryItem(
        val timestamp: Long,
        val label: RiskLabel,
        val score: Int,
        val snippet: String,
        val scamType: ScamType = ScamType.None
    )
}
