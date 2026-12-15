package com.example.momoguard

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.provider.Telephony
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class HomePage { Phone, Contacts, Messages, Guard }

    private val permissionRequestCode = 2001
    private val keypadItems = listOf(
        "1" to "",
        "2" to "ABC",
        "3" to "DEF",
        "4" to "GHI",
        "5" to "JKL",
        "6" to "MNO",
        "7" to "PQRS",
        "8" to "TUV",
        "9" to "WXYZ",
        "*" to "",
        "0" to "+",
        "#" to ""
    )

    private lateinit var analyzer: MomoGuardAnalyzer
    private lateinit var tvModelStatus: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvSmsPermission: TextView
    private lateinit var tvSendPermission: TextView
    private lateinit var tvPhonePermission: TextView
    private lateinit var tvContactsPermission: TextView
    private lateinit var tvSmsRoleStatus: TextView
    private lateinit var tvCallScreeningRoleStatus: TextView
    private lateinit var tvCallRedirectionRoleStatus: TextView
    private lateinit var tvDialerRoleStatus: TextView
    private lateinit var tvPhoneSummaryTitle: TextView
    private lateinit var tvPhoneSummaryBody: TextView
    private lateinit var tvMessagesSummaryTitle: TextView
    private lateinit var tvMessagesSummaryBody: TextView
    private lateinit var tvDialerNumber: TextView
    private lateinit var dialerGrid: GridLayout
    private lateinit var btnDialerBackspace: MaterialButton
    private lateinit var btnDialCall: MaterialButton
    private lateinit var btnOpenContactsFromPhone: MaterialButton
    private lateinit var contactsList: LinearLayout
    private lateinit var conversationList: LinearLayout
    private lateinit var callList: LinearLayout
    private lateinit var threatLogList: LinearLayout
    private lateinit var guardStatsContainer: LinearLayout
    private lateinit var tvMessagesEmpty: TextView
    private lateinit var tvCallsEmpty: TextView
    private lateinit var btnClearMessages: Button
    private lateinit var btnStartMessage: MaterialButton
    private lateinit var btnRequestSmsRole: MaterialButton
    private lateinit var btnRequestCallScreeningRole: MaterialButton
    private lateinit var btnRequestCallRedirectionRole: MaterialButton
    private lateinit var btnRequestDialerRole: MaterialButton
    private lateinit var btnInjectTestMessage: MaterialButton
    private lateinit var btnFillFraudTemplate: MaterialButton
    private lateinit var btnFillSafeTemplate: MaterialButton
    private lateinit var btnFillOfficialTemplate: MaterialButton
    private lateinit var etContactSearch: EditText
    private lateinit var etMessageSearch: EditText
    private lateinit var etTestSender: EditText
    private lateinit var etTestMessage: EditText
    private lateinit var pagePhone: View
    private lateinit var pageContacts: View
    private lateinit var pageMessages: View
    private lateinit var pageGuard: View
    private lateinit var navPhone: LinearLayout
    private lateinit var navContacts: LinearLayout
    private lateinit var navMessages: LinearLayout
    private lateinit var navGuard: LinearLayout

    private var currentPage = HomePage.Phone
    private var dialedNumber = ""
    private var pendingCallNumber: String? = null
    private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    private val fraudTemplate = "URGENT: Your wallet has been blocked. Confirm your PIN now at https://restore-wallet.example to avoid suspension."
    private val safeTemplate = "Please pick up bread on your way home. We are eating at 7."
    private val officialTemplate = "Your MoMo transaction of GHS 45.00 to 024XXXXXXX was successful. Fee GHS 0.45. Ref TXN240618."
    private val roleRequestLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        renderRoleState()
    }
    private val callPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val number = pendingCallNumber
        pendingCallNumber = null
        if (!number.isNullOrBlank()) {
            if (granted) {
                placeTelecomCall(number)
            } else {
                openSystemDialer(number)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        analyzer = MomoGuardAnalyzer(applicationContext)
        bindViews()
        buildKeypad()
        bindActions()
        renderPermissionState()
        renderAll()
        checkAndRequestPermissions()
        renderRoleState()
        warmUpModel()
        handleIncomingIntent(intent)
        switchPage(HomePage.Phone)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        renderAll()
        renderRoleState()
    }

    override fun onDestroy() {
        analyzer.close()
        super.onDestroy()
    }

    private fun bindViews() {
        tvModelStatus = findViewById(R.id.tvModelStatus)
        tvStatus = findViewById(R.id.tvStatus)
        tvSmsPermission = findViewById(R.id.tvSmsPermission)
        tvSendPermission = findViewById(R.id.tvSendPermission)
        tvPhonePermission = findViewById(R.id.tvPhonePermission)
        tvContactsPermission = findViewById(R.id.tvContactsPermission)
        tvSmsRoleStatus = findViewById(R.id.tvSmsRoleStatus)
        tvCallScreeningRoleStatus = findViewById(R.id.tvCallScreeningRoleStatus)
        tvCallRedirectionRoleStatus = findViewById(R.id.tvCallRedirectionRoleStatus)
        tvDialerRoleStatus = findViewById(R.id.tvDialerRoleStatus)
        tvPhoneSummaryTitle = findViewById(R.id.tvPhoneSummaryTitle)
        tvPhoneSummaryBody = findViewById(R.id.tvPhoneSummaryBody)
        tvMessagesSummaryTitle = findViewById(R.id.tvMessagesSummaryTitle)
        tvMessagesSummaryBody = findViewById(R.id.tvMessagesSummaryBody)
        tvDialerNumber = findViewById(R.id.tvDialerNumber)
        dialerGrid = findViewById(R.id.dialerGrid)
        btnDialerBackspace = findViewById(R.id.btnDialerBackspace)
        btnDialCall = findViewById(R.id.btnDialCall)
        btnOpenContactsFromPhone = findViewById(R.id.btnOpenContactsFromPhone)
        contactsList = findViewById(R.id.contactsList)
        conversationList = findViewById(R.id.conversationList)
        callList = findViewById(R.id.callList)
        threatLogList = findViewById(R.id.threatLogList)
        guardStatsContainer = findViewById(R.id.guardStatsContainer)
        tvMessagesEmpty = findViewById(R.id.tvMessagesEmpty)
        tvCallsEmpty = findViewById(R.id.tvCallsEmpty)
        btnClearMessages = findViewById(R.id.btnClearMessages)
        btnStartMessage = findViewById(R.id.btnStartMessage)
        btnRequestSmsRole = findViewById(R.id.btnRequestSmsRole)
        btnRequestCallScreeningRole = findViewById(R.id.btnRequestCallScreeningRole)
        btnRequestCallRedirectionRole = findViewById(R.id.btnRequestCallRedirectionRole)
        btnRequestDialerRole = findViewById(R.id.btnRequestDialerRole)
        btnInjectTestMessage = findViewById(R.id.btnInjectTestMessage)
        btnFillFraudTemplate = findViewById(R.id.btnFillFraudTemplate)
        btnFillSafeTemplate = findViewById(R.id.btnFillSafeTemplate)
        btnFillOfficialTemplate = findViewById(R.id.btnFillOfficialTemplate)
        etContactSearch = findViewById(R.id.etContactSearch)
        etMessageSearch = findViewById(R.id.etMessageSearch)
        etTestSender = findViewById(R.id.etTestSender)
        etTestMessage = findViewById(R.id.etTestMessage)
        pagePhone = findViewById(R.id.pagePhone)
        pageContacts = findViewById(R.id.pageContacts)
        pageMessages = findViewById(R.id.pageMessages)
        pageGuard = findViewById(R.id.pageGuard)
        navPhone = findViewById(R.id.navPhone)
        navContacts = findViewById(R.id.navContacts)
        navMessages = findViewById(R.id.navMessages)
        navGuard = findViewById(R.id.navGuard)
    }

    private fun buildKeypad() {
        dialerGrid.removeAllViews()
        keypadItems.forEach { (digit, letters) ->
            val button = MaterialButton(this).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = dp(72)
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(6), dp(6), dp(6), dp(6))
                }
                setBackgroundResource(R.drawable.bg_keypad_button)
                setTextColor(color(R.color.guard_text))
                cornerRadius = dp(28)
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minHeight = 0
                isAllCaps = false
                text = if (letters.isBlank()) digit else "$digit\n$letters"
                textSize = if (letters.isBlank()) 24f else 18f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setOnClickListener { appendDigit(digit) }
            }
            dialerGrid.addView(button)
        }
    }

    private fun bindActions() {
        navPhone.setOnClickListener { switchPage(HomePage.Phone) }
        navContacts.setOnClickListener { switchPage(HomePage.Contacts) }
        navMessages.setOnClickListener { switchPage(HomePage.Messages) }
        navGuard.setOnClickListener { switchPage(HomePage.Guard) }

        btnDialerBackspace.setOnClickListener {
            dialedNumber = dialedNumber.dropLast(1)
            renderDialedNumber()
        }
        btnDialCall.setOnClickListener { placeDialedCall() }
        btnOpenContactsFromPhone.setOnClickListener { switchPage(HomePage.Contacts) }
        btnStartMessage.setOnClickListener {
            switchPage(HomePage.Contacts)
            etContactSearch.requestFocus()
            Toast.makeText(this, "Choose a contact to start a conversation.", Toast.LENGTH_SHORT).show()
        }
        btnRequestSmsRole.setOnClickListener { requestSmsRole() }
        btnRequestCallScreeningRole.setOnClickListener { requestCallScreeningRole() }
        btnRequestCallRedirectionRole.setOnClickListener { requestCallRedirectionRole() }
        btnRequestDialerRole.setOnClickListener { requestDialerRole() }
        btnFillFraudTemplate.setOnClickListener {
            etTestSender.setText("+233549998888")
            etTestMessage.setText(fraudTemplate)
            etTestMessage.setSelection(etTestMessage.text?.length ?: 0)
        }
        btnFillSafeTemplate.setOnClickListener {
            etTestSender.setText("+233241234567")
            etTestMessage.setText(safeTemplate)
            etTestMessage.setSelection(etTestMessage.text?.length ?: 0)
        }
        btnFillOfficialTemplate.setOnClickListener {
            etTestSender.setText("mobilemoney")
            etTestMessage.setText(officialTemplate)
            etTestMessage.setSelection(etTestMessage.text?.length ?: 0)
        }
        btnInjectTestMessage.setOnClickListener { injectTestMessage() }

        btnClearMessages.setOnClickListener {
            GuardStore.clearMessages(applicationContext)
            renderMessages()
            renderGuard()
        }

        findViewById<Button>(R.id.btnOpenTools).setOnClickListener {
            startActivity(Intent(this, GuardToolsActivity::class.java))
        }

        etContactSearch.doAfterTextChanged { renderContacts(it?.toString().orEmpty()) }
        etMessageSearch.doAfterTextChanged { renderMessages(it?.toString().orEmpty()) }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (BuildConfig.DEBUG && intent?.data?.scheme == "momoguard") {
            handleDebugPreviewUri(intent.data)
            return
        }

        if (intent?.action == Intent.ACTION_DIAL) {
            intent.data?.schemeSpecificPart
                ?.takeIf { it.isNotBlank() }
                ?.let { number ->
                    dialedNumber = number
                    renderDialedNumber()
                    switchPage(HomePage.Phone)
                }
            return
        }

        val sharedText = when {
            intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)
            }
            else -> null
        } ?: return

        if (sharedText.isBlank()) return
        startActivity(Intent(this, GuardToolsActivity::class.java).apply {
            putExtra("prefill_message", sharedText)
        })
    }

    private fun handleDebugPreviewUri(uri: Uri?) {
        when (uri?.host) {
            "preview" -> when (uri.pathSegments.firstOrNull()) {
                "popup" -> {
                    val state = uri.getQueryParameter("state") ?: "danger"
                    val popupIntent = Intent(this, CallPopupActivity::class.java).apply {
                        putExtra("phone_number", "+233 24 000 0000")
                        when (state) {
                            "safe" -> putExtra("mode", "demo_known")
                            "watch" -> putExtra("mode", "demo_unknown")
                            else -> {
                                putExtra("mode", "demo_unknown")
                                putExtra("pattern_title", "Likely scam call")
                                putExtra("pattern_detail", "Risky SMS from this number 3 min ago. Do not send money or share a PIN.")
                                putExtra("pattern_score", 82)
                                putExtra("pattern_label", RiskLabel.Danger.name)
                            }
                        }
                    }
                    startActivity(popupIntent)
                }
                "sidebar" -> {
                    val openNow = uri.getQueryParameter("open") == "1"
                    val withWaiting = uri.getQueryParameter("waiting") == "1"
                    startActivity(
                        Intent(this, CallSessionActivity::class.java).apply {
                            putExtra(CallSessionActivity.EXTRA_DEMO_MODE, true)
                            putExtra(CallSessionActivity.EXTRA_DEMO_NUMBER, "+233 24 000 0000")
                            putExtra(CallSessionActivity.EXTRA_DEMO_SCORE, 82)
                            putExtra(CallSessionActivity.EXTRA_DEMO_LABEL, RiskLabel.Danger.name)
                            putExtra(CallSessionActivity.EXTRA_DEMO_OPEN_SIDEBAR, openNow)
                            putExtra(CallSessionActivity.EXTRA_DEMO_WAITING, withWaiting)
                        }
                    )
                }
                "overlay" -> {
                    if (!GuardOverlayService.canDrawOverlays(this)) {
                        Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                        startActivity(GuardOverlayService.overlayPermissionIntent(this))
                    } else {
                        GuardOverlayService.showCallAlert(
                            context = this,
                            number = "+233 24 000 0000",
                            displayName = "+233 24 000 0000",
                            knownContact = false,
                            label = RiskLabel.Danger,
                            score = 82,
                            title = ScamType.PinOrOtpRequest.headline(twi = false),
                            detail = ScamType.PinOrOtpRequest.rule(twi = false),
                            showBanner = true,
                            scamType = ScamType.PinOrOtpRequest
                        )
                        // Send user to Home / stock Phone so they immediately see the overlay floating over other apps.
                        moveTaskToBack(true)
                    }
                }
                "fatigue" -> {
                    // Proposal 1 + 3 preview: polymorphic Danger pop-up varied by scam type (pin | telco | reversal | sim | family | prize).
                    val scamType = when (uri.getQueryParameter("type")?.lowercase(Locale.US)) {
                        "telco" -> ScamType.FakeTelcoClaim
                        "reversal" -> ScamType.FakeReversal
                        "sim" -> ScamType.SimBlockThreat
                        "family" -> ScamType.FamilyEmergency
                        "prize" -> ScamType.FakePrize
                        else -> ScamType.PinOrOtpRequest
                    }
                    if (!GuardOverlayService.canDrawOverlays(this)) {
                        Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                        startActivity(GuardOverlayService.overlayPermissionIntent(this))
                    } else {
                        GuardOverlayService.showCallAlert(
                            context = this,
                            number = "+233 50 267 9402",
                            displayName = "+233 50 267 9402",
                            knownContact = false,
                            label = RiskLabel.Danger,
                            score = 88,
                            title = scamType.headline(twi = false),
                            detail = scamType.rule(twi = false),
                            showBanner = true,
                            scamType = scamType
                        )
                        moveTaskToBack(true)
                    }
                }
                "decisionpoint" -> {
                    // Proposal 2 preview: deep RAIL-teal one-rule Decision-Point card floating over other apps.
                    val mode = uri.getQueryParameter("mode")?.lowercase(Locale.US) ?: "card"
                    if (!GuardOverlayService.canDrawOverlays(this)) {
                        Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                        startActivity(GuardOverlayService.overlayPermissionIntent(this))
                    } else if (mode == "accessibility") {
                        GuardPreferences.setDecisionPointEnabled(this, true)
                        startActivity(GuardDecisionAccessibilityService.accessibilitySettingsIntent())
                    } else if (mode == "live") {
                        // Armed live demo: Guard stays a quiet edge handle on the unknown call
                        // and opens the Decision-Point card automatically ONLY when the user opens
                        // reopens the Phone app (*170#), gets a USSD/STK popup, or opens a MoMo app.
                        if (!DecisionPointMonitor.hasAnyMonitorPermission(this)) {
                            Toast.makeText(
                                this,
                                "Enable MoMoGuard Decision-Point Shield in Accessibility (or Usage Access) first.",
                                Toast.LENGTH_LONG
                            ).show()
                            startActivity(GuardDecisionAccessibilityService.accessibilitySettingsIntent())
                        } else {
                            GuardPreferences.setDecisionPointEnabled(this, true)
                            GuardOverlayService.showCallAlert(
                                context = this,
                                number = "+233 50 267 9402",
                                displayName = "+233 50 267 9402",
                                knownContact = false,
                                label = RiskLabel.Watch,
                                score = 45,
                                title = "Unknown caller",
                                detail = "Guard stays quiet until you reopen the Phone app for USSD (*170#), open a MoMo app, or get a USSD/STK popup.",
                                showBanner = false,
                                scamType = ScamType.PinOrOtpRequest
                            )
                            Toast.makeText(
                                this,
                                "Unknown call active (quiet handle). Reopen Phone (*170#), open a MoMo app, or trigger a USSD popup.",
                                Toast.LENGTH_LONG
                            ).show()
                            moveTaskToBack(true)
                        }
                    } else {
                        GuardOverlayService.showDecisionPointPreview(this, ScamType.PinOrOtpRequest)
                        moveTaskToBack(true)
                    }
                }
                "callwaiting" -> {
                    if (!GuardOverlayService.canDrawOverlays(this)) {
                        Toast.makeText(this, R.string.overlay_permission_prompt, Toast.LENGTH_LONG).show()
                        startActivity(GuardOverlayService.overlayPermissionIntent(this))
                    } else {
                        // Step 1: active saved-contact call (quiet green edge handle).
                        GuardOverlayService.showCallAlert(
                            context = this,
                            number = "+233 24 111 2233",
                            displayName = "Mom",
                            knownContact = true,
                            label = RiskLabel.Safe,
                            score = 10,
                            title = "Saved contact",
                            detail = "Saved in your contacts. Guard stays quiet during the call.",
                            showBanner = false,
                            scamType = ScamType.None
                        )
                        // Step 2: incoming scam call arrives during the active call (call waiting).
                        GuardOverlayService.showCallAlert(
                            context = this,
                            number = "+233 50 267 9402",
                            displayName = "+233 50 267 9402",
                            knownContact = false,
                            label = RiskLabel.Danger,
                            score = 82,
                            title = ScamType.FakeReversal.headline(twi = false),
                            detail = ScamType.FakeReversal.rule(twi = false),
                            showBanner = true,
                            isCallWaiting = true,
                            scamType = ScamType.FakeReversal
                        )
                        moveTaskToBack(true)
                    }
                }
            }
        }
    }

    private fun switchPage(page: HomePage) {
        currentPage = page
        pagePhone.visibility = if (page == HomePage.Phone) View.VISIBLE else View.GONE
        pageContacts.visibility = if (page == HomePage.Contacts) View.VISIBLE else View.GONE
        pageMessages.visibility = if (page == HomePage.Messages) View.VISIBLE else View.GONE
        pageGuard.visibility = if (page == HomePage.Guard) View.VISIBLE else View.GONE
        setNavState(navPhone, page == HomePage.Phone)
        setNavState(navContacts, page == HomePage.Contacts)
        setNavState(navMessages, page == HomePage.Messages)
        setNavState(navGuard, page == HomePage.Guard)
    }

    private fun setNavState(item: LinearLayout, active: Boolean) {
        item.setBackgroundResource(if (active) R.drawable.bg_nav_item_active else R.drawable.bg_nav_item_inactive)
        val tint = color(if (active) R.color.guard_primary else R.color.guard_text_muted)
        for (index in 0 until item.childCount) {
            when (val child = item.getChildAt(index)) {
                is ImageView -> child.setColorFilter(tint)
                is TextView -> child.setTextColor(tint)
            }
        }
    }

    private fun appendDigit(digit: String) {
        dialedNumber += if (digit == "0" && dialedNumber.isEmpty()) "+" else digit
        renderDialedNumber()
    }

    private fun renderDialedNumber() {
        tvDialerNumber.text = dialedNumber.ifBlank { "Enter a number" }
        tvDialerNumber.setTextColor(
            color(if (dialedNumber.isBlank()) R.color.guard_text_muted else R.color.guard_text)
        )
    }

    private fun placeDialedCall() {
        if (dialedNumber.length < 3) {
            Toast.makeText(this, "Enter a phone number first.", Toast.LENGTH_SHORT).show()
            return
        }
        startCallFlow(dialedNumber)
    }

    private fun startCallFlow(number: String) {
        val known = PhoneDirectory.trustedContact(this, number)
        GuardStore.saveCallIfFresh(
            applicationContext,
            GuardCall(
                id = System.currentTimeMillis(),
                timestamp = System.currentTimeMillis(),
                number = number,
                knownContact = known,
                type = RecentCallType.Outgoing
            )
        )
        renderCalls()
        renderGuard()
        if (isRoleHeld(RoleManager.ROLE_DIALER)) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                placeTelecomCall(number)
            } else {
                pendingCallNumber = number
                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
            }
        } else {
            openSystemDialer(number)
        }
    }

    private fun placeTelecomCall(number: String) {
        val telecomManager = getSystemService(TelecomManager::class.java)
        if (telecomManager == null) {
            openSystemDialer(number)
            return
        }
        runCatching {
            telecomManager.placeCall(Uri.fromParts("tel", number, null), Bundle())
        }.onFailure {
            openSystemDialer(number)
        }
    }

    private fun openSystemDialer(number: String) {
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}"))
        startActivity(dialIntent)
    }

    private fun renderAll() {
        renderDialedNumber()
        renderContacts()
        renderMessages()
        renderCalls()
        renderGuard()
    }

    private fun renderContacts(filter: String = "") {
        contactsList.removeAllViews()
        val query = filter.trim()
        val matches = PhoneDirectory.contactsOnly(this).filter { contact ->
            query.isBlank() ||
                contact.name.contains(query, ignoreCase = true) ||
                contact.address.contains(query, ignoreCase = true)
        }

        if (matches.isEmpty()) {
            contactsList.addView(emptyState("No contacts matched \"$query\"."))
            return
        }

        matches.forEach { contact ->
            contactsList.addView(createContactRow(contact))
        }
    }

    private fun createContactRow(contact: GuardContact): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setBackgroundResource(R.drawable.bg_list_row)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        row.addView(contactAvatar(contact.initials, PhoneDirectory.color(this, contact.address)))
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
            addView(TextView(this@MainActivity).apply {
                text = contact.name
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.guard_text))
            })
            addView(TextView(this@MainActivity).apply {
                text = when (contact.type) {
                    ContactType.OfficialSender -> "Official sender - ${contact.address}"
                    else -> contact.address
                }
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(4), 0, 0)
            })
        })

        if (contact.type != ContactType.OfficialSender) {
            row.addView(circleIconButton(R.drawable.ic_phone_guard, R.color.guard_safe) {
                startCallFlow(contact.address)
            })
        }
        row.addView(circleIconButton(R.drawable.ic_messages, R.color.guard_primary) {
            openThread(contact.address)
        }.apply {
            if (contact.type != ContactType.OfficialSender) {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(10)
            }
        })
        return row
    }

    private fun renderMessages(filter: String = "") {
        val summaries = GuardStore.loadConversationSummaries(applicationContext, filter)
        conversationList.removeAllViews()
        tvMessagesEmpty.visibility = if (summaries.isEmpty()) View.VISIBLE else View.GONE
        tvMessagesEmpty.text = if (isRoleHeld(RoleManager.ROLE_SMS)) {
            "Your conversations will show up here, with warnings only when something looks off."
        } else {
            "Set MoMoGuard as the default messaging app to pull live SMS into this inbox."
        }
        val hasLocalMessages = GuardStore.hasLocalMessages(applicationContext)
        btnClearMessages.isEnabled = hasLocalMessages
        btnClearMessages.alpha = if (hasLocalMessages) 1f else 0.45f
        renderMessagesSummary(summaries)

        summaries.forEach { summary ->
            conversationList.addView(createConversationRow(summary))
        }
    }

    private fun createConversationRow(summary: ConversationSummary): View {
        val showRisk = summary.lastIncomingLabel == RiskLabel.Watch || summary.lastIncomingLabel == RiskLabel.Danger
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setBackgroundResource(R.drawable.bg_list_row)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener { openThread(summary.address) }
        }

        row.addView(contactAvatar(PhoneDirectory.initials(this, summary.address), PhoneDirectory.color(this, summary.address)))
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = summary.title
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(color(R.color.guard_text))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(this@MainActivity).apply {
                    text = dateFormat.format(Date(summary.timestamp))
                    textSize = 11f
                    setTextColor(color(R.color.guard_text_muted))
                })
            })
            addView(TextView(this@MainActivity).apply {
                text = summary.preview
                textSize = 13f
                setTextColor(color(R.color.guard_text_muted))
                maxLines = 1
                setPadding(0, dp(4), 0, 0)
            })
            when {
                showRisk -> {
                    addView(statusChip(summary))
                    if (summary.lastMessageSimulated) {
                        addView(simulatedChip())
                    }
                }
                summary.lastMessageSimulated -> addView(simulatedChip())
                summary.contact?.type == ContactType.OfficialSender -> addView(TextView(this@MainActivity).apply {
                    text = "Official sender"
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setBackgroundResource(R.drawable.bg_pill_neutral)
                    setTextColor(color(R.color.guard_primary))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                })
            }
        })
        if (summary.address.matches(Regex("^[+0-9]{3,}$"))) {
            row.addView(circleIconButton(R.drawable.ic_phone_guard, R.color.guard_primary) {
                startCallFlow(summary.address)
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(10)
            })
        }
        return row
    }

    private fun statusChip(summary: ConversationSummary): TextView {
        val label = summary.lastIncomingLabel ?: RiskLabel.Watch
        val text = when (label) {
            RiskLabel.Danger -> "Needs review ${summary.lastIncomingScore ?: 0}%"
            RiskLabel.Watch -> "Check sender ${summary.lastIncomingScore ?: 0}%"
            RiskLabel.Safe -> "Safe"
        }
        return TextView(this).apply {
            this.text = text
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setBackgroundResource(
                when (label) {
                    RiskLabel.Safe -> R.drawable.bg_pill_safe
                    RiskLabel.Watch -> R.drawable.bg_pill_warning
                    RiskLabel.Danger -> R.drawable.bg_pill_danger
                }
            )
            setTextColor(color(colorFor(label)))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }
    }

    private fun simulatedChip(): TextView {
        return TextView(this).apply {
            text = "In-app test"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setBackgroundResource(R.drawable.bg_pill_neutral)
            setTextColor(color(R.color.guard_primary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }
    }

    private fun openThread(address: String) {
        startActivity(Intent(this, MessageThreadActivity::class.java).apply {
            putExtra("address", address)
        })
    }

    private fun renderCalls() {
        val calls = CallHistoryRepository.loadRecentCalls(applicationContext)
        callList.removeAllViews()
        tvCallsEmpty.visibility = if (calls.isEmpty()) View.VISIBLE else View.GONE
        tvCallsEmpty.text = if (CallHistoryRepository.hasCallLogAccess(applicationContext)) {
            "Recent calls will appear here."
        } else {
            "Grant call history access or default phone role to mirror Android recents here."
        }
        renderPhoneSummary(calls)
        calls.forEach { call ->
            callList.addView(createCallRow(call))
        }
    }

    private fun createCallRow(call: RecentCallEntry): View {
        val contact = PhoneDirectory.findContact(this, call.number)
        val title = call.displayName.ifBlank {
            contact?.name ?: if (call.knownContact) "Known contact" else "Unknown caller"
        }
        val subtitle = buildCallSubtitle(call)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setBackgroundResource(R.drawable.bg_list_row)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        row.addView(contactAvatar(PhoneDirectory.initials(this, call.number), PhoneDirectory.color(this, call.number)))
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.guard_text))
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(4), 0, 0)
            })
            addView(TextView(this@MainActivity).apply {
                text = buildCallChipLabel(call)
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setBackgroundResource(callChipBackground(call))
                setTextColor(color(callChipColor(call)))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(6)
                }
            })
        })
        if (call.number.matches(Regex("^[+0-9]{3,}$"))) {
            row.addView(circleIconButton(R.drawable.ic_messages, R.color.guard_primary) {
                openThread(call.number)
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(10)
            })
        }
        row.addView(circleIconButton(R.drawable.ic_phone_guard, R.color.guard_primary) {
            startCallFlow(call.number)
        })
        return row
    }

    private fun renderPhoneSummary(calls: List<RecentCallEntry>) {
        val repeatedUnknown = calls.count { !it.knownContact && it.repeatedCount > 1 }
        val missed = calls.count { it.type == RecentCallType.Missed || it.type == RecentCallType.Rejected }
        val accessReady = CallHistoryRepository.hasCallLogAccess(applicationContext)
        tvPhoneSummaryTitle.text = when {
            calls.isEmpty() && accessReady -> "Recent calls will appear here as they happen."
            calls.isEmpty() -> "Grant call history access for a full recents view."
            repeatedUnknown > 0 -> "$repeatedUnknown unknown caller patterns noticed."
            missed > 0 -> "$missed missed calls waiting for a callback."
            else -> "Android call history is synced into MoMoGuard."
        }
        tvPhoneSummaryBody.text = when {
            !accessReady -> "MoMoGuard can still place and screen calls, but it needs call history access to mirror system recents cleanly."
            calls.isEmpty() -> "Once calls start flowing through Android, MoMoGuard will keep recent activity and guard signals in one place."
            else -> "Recents blend system history with live guard signals so repeated unknown numbers and missed patterns stand out without taking over the UI."
        }
    }

    private fun renderMessagesSummary(summaries: List<ConversationSummary>) {
        val suspiciousThreads = summaries.count {
            it.lastIncomingLabel == RiskLabel.Watch || it.lastIncomingLabel == RiskLabel.Danger
        }
        val smsHeld = isRoleHeld(RoleManager.ROLE_SMS)
        tvMessagesSummaryTitle.text = when {
            suspiciousThreads > 0 -> "$suspiciousThreads conversation${if (suspiciousThreads == 1) "" else "s"} need a second look."
            summaries.isEmpty() -> "Your inbox is ready."
            else -> "Inbox looks clear."
        }
        tvMessagesSummaryBody.text = when {
            !smsHeld -> "Set MoMoGuard as the default messaging app to pull live SMS directly into this inbox."
            summaries.isEmpty() -> "Live SMS, sent messages, and in-app test deliveries will appear here once Android routes them through MoMoGuard."
            else -> "Most threads stay visually quiet. Guard banners only appear when a sender, link, or pressure pattern actually needs attention."
        }
    }

    private fun buildCallSubtitle(call: RecentCallEntry): String {
        val time = dateFormat.format(Date(call.timestamp))
        val duration = if (call.durationSeconds > 0) " - ${formatDuration(call.durationSeconds)}" else ""
        return when (call.type) {
            RecentCallType.Outgoing -> "${call.number} - Outgoing - $time$duration"
            RecentCallType.Missed -> "${call.number} - Missed - $time"
            RecentCallType.Rejected -> "${call.number} - Rejected - $time"
            RecentCallType.Blocked -> "${call.number} - Blocked - $time"
            RecentCallType.Voicemail -> "${call.number} - Voicemail - $time"
            RecentCallType.Incoming -> "${call.number} - Incoming - $time$duration"
            RecentCallType.Unknown -> "${call.number} - $time"
        }
    }

    private fun buildCallChipLabel(call: RecentCallEntry): String {
        return when {
            !call.knownContact && call.repeatedCount > 1 -> "Repeated caller"
            call.type == RecentCallType.Missed -> "Missed"
            call.type == RecentCallType.Rejected -> "Rejected"
            call.type == RecentCallType.Blocked -> "Blocked"
            call.knownContact -> "Saved contact"
            else -> "Unsaved number"
        }
    }

    private fun callChipBackground(call: RecentCallEntry): Int {
        return when {
            !call.knownContact && call.repeatedCount > 1 -> R.drawable.bg_pill_danger
            call.type == RecentCallType.Missed || call.type == RecentCallType.Rejected -> R.drawable.bg_pill_warning
            call.type == RecentCallType.Blocked -> R.drawable.bg_pill_danger
            call.knownContact -> R.drawable.bg_pill_safe
            else -> R.drawable.bg_pill_warning
        }
    }

    private fun callChipColor(call: RecentCallEntry): Int {
        return when {
            !call.knownContact && call.repeatedCount > 1 -> R.color.guard_danger
            call.type == RecentCallType.Missed || call.type == RecentCallType.Rejected -> R.color.guard_warning
            call.type == RecentCallType.Blocked -> R.color.guard_danger
            call.knownContact -> R.color.guard_safe
            else -> R.color.guard_warning
        }
    }

    private fun formatDuration(durationSeconds: Long): String {
        val minutes = durationSeconds / 60
        val seconds = durationSeconds % 60
        return if (minutes > 0) {
            "${minutes}m ${seconds}s"
        } else {
            "${seconds}s"
        }
    }

    private fun renderGuard() {
        val allMessages = GuardStore.loadAllMessages(applicationContext)
        val calls = CallHistoryRepository.loadRecentCalls(applicationContext)
        val suspiciousMessages = allMessages.count {
            it.direction == MessageDirection.Incoming && (it.label == RiskLabel.Watch || it.label == RiskLabel.Danger)
        }
        val suspiciousThreads = GuardStore.loadConversationSummaries(applicationContext).count {
            it.lastIncomingLabel == RiskLabel.Watch || it.lastIncomingLabel == RiskLabel.Danger
        }
        val unknownCalls = calls.count { !it.knownContact }
        val repeatedUnknownCallers = calls
            .filter { !it.knownContact }
            .groupBy { PhoneDirectory.normalizeAddress(it.number) }
            .count { it.value.size > 1 }

        guardStatsContainer.removeAllViews()
        guardStatsContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(statCard("Messages checked", allMessages.count { it.direction == MessageDirection.Incoming }.toString(), R.color.guard_primary).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(statCard("Needs review", suspiciousMessages.toString(), R.color.guard_warning).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10)
                }
            })
        })
        guardStatsContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            addView(statCard("Unknown callers", unknownCalls.toString(), R.color.guard_danger).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(statCard("Patterns noticed", (repeatedUnknownCallers + suspiciousThreads).toString(), R.color.guard_safe).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10)
                }
            })
        })

        val alerts = mutableListOf<Pair<Long, View>>()
        GuardStore.loadConversationSummaries(applicationContext)
            .filter { it.lastIncomingLabel == RiskLabel.Danger || it.lastIncomingLabel == RiskLabel.Watch }
            .take(5)
            .forEach { summary ->
                val title = if (summary.lastIncomingLabel == RiskLabel.Danger) {
                    "Message thread needs review"
                } else {
                    "Message thread worth checking"
                }
                alerts += summary.timestamp to alertRow(
                    title = title,
                    detail = "${summary.title}: ${summary.preview.take(72)}${if (summary.preview.length > 72) "..." else ""}",
                    label = summary.lastIncomingLabel ?: RiskLabel.Watch
                )
            }

        calls.filter { !it.knownContact }
            .groupBy { PhoneDirectory.normalizeAddress(it.number) }
            .values
            .filter { it.size > 1 }
            .sortedByDescending { group -> group.maxOf { it.timestamp } }
            .take(4)
            .forEach { group ->
                val latest = group.maxByOrNull { it.timestamp } ?: return@forEach
                alerts += latest.timestamp to alertRow(
                    title = "Repeated unknown caller",
                    detail = "${latest.number} has tried ${group.size} times recently.",
                    label = RiskLabel.Watch
                )
            }

        threatLogList.removeAllViews()
        if (alerts.isEmpty()) {
            threatLogList.addView(TextView(this).apply {
                text = "No active issues. The guard center will surface repeated unknown callers and suspicious message threads."
                textSize = 14f
                setTextColor(color(R.color.guard_text_muted))
            })
        } else {
            alerts.sortedByDescending { it.first }.take(8).forEach { threatLogList.addView(it.second) }
        }
    }

    private fun warmUpModel() {
        tvModelStatus.text = "Checking"
        tvModelStatus.setBackgroundResource(R.drawable.bg_pill_neutral)
        tvModelStatus.setTextColor(color(R.color.guard_primary))
        Thread {
            val status = analyzer.warmUp()
            runOnUiThread {
                tvModelStatus.text = if (status.ready) "Protected" else "Limited"
                tvModelStatus.setBackgroundResource(
                    if (status.ready) R.drawable.bg_pill_safe else R.drawable.bg_pill_warning
                )
                tvModelStatus.setTextColor(
                    color(if (status.ready) R.color.guard_safe else R.color.guard_warning)
                )
            }
        }.start()
    }

    private fun checkAndRequestPermissions() {
        val toRequest = requestedPermissions().filter { !hasPermission(it) }.toTypedArray()
        if (toRequest.isNotEmpty()) {
            tvStatus.text = "Enable inbox, compose, call history, and contacts access for a complete phone and messaging experience."
            ActivityCompat.requestPermissions(this, toRequest, permissionRequestCode)
        } else {
            tvStatus.text = "Calls, messages, and quiet protection are fully available inside the app."
        }
    }

    private fun renderPermissionState() {
        val smsAccess = hasPermission(Manifest.permission.RECEIVE_SMS) &&
            (hasPermission(Manifest.permission.READ_SMS) || isRoleHeld(RoleManager.ROLE_SMS))
        val callAccess = hasPermission(Manifest.permission.READ_PHONE_STATE) &&
            (hasPermission(Manifest.permission.READ_CALL_LOG) || isRoleHeld(RoleManager.ROLE_DIALER))
        renderPermissionBadge(
            tvSmsPermission,
            smsAccess,
            "Inbox ready",
            "Inbox access"
        )
        renderPermissionBadge(tvSendPermission, hasPermission(Manifest.permission.SEND_SMS), "Compose ready", "Compose access")
        renderPermissionBadge(
            tvPhonePermission,
            callAccess,
            "Calls ready",
            "Call access"
        )
        renderPermissionBadge(tvContactsPermission, hasPermission(Manifest.permission.READ_CONTACTS), "Contacts ready", "Contacts")
    }

    private fun renderRoleState() {
        val smsHeld = isRoleHeld(RoleManager.ROLE_SMS)
        val screeningHeld = isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        val dialerHeld = isRoleHeld(RoleManager.ROLE_DIALER)
        val redirectionHeld = isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)

        tvCallRedirectionRoleStatus.setText(
            when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> R.string.role_redirection_unsupported
                redirectionHeld -> R.string.role_redirection_granted
                else -> R.string.role_redirection_missing
            }
        )
        btnRequestCallRedirectionRole.isEnabled = !redirectionHeld && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        btnRequestCallRedirectionRole.alpha = if (btnRequestCallRedirectionRole.isEnabled) 1f else 0.55f

        tvSmsRoleStatus.text = if (smsHeld) {
            "Messaging role granted. Android can now deliver live SMS traffic directly into MoMoGuard."
        } else {
            "Messaging role not granted. Another app still owns the system inbox."
        }
        tvCallScreeningRoleStatus.text = if (screeningHeld) {
            "Call screening role granted. Unknown incoming calls can be screened in real time."
        } else {
            "Call screening role not granted. Real-time caller checks stay limited until Android routes screening here."
        }
        tvDialerRoleStatus.text = if (dialerHeld) {
            "Default dialer role is active. Outgoing and in-call UI can stay inside MoMoGuard."
        } else {
            "Default dialer role is not granted yet. Request it after confirming the call screen works for your device."
        }

        btnRequestSmsRole.isEnabled = !smsHeld
        btnRequestSmsRole.alpha = if (smsHeld) 0.55f else 1f
        btnRequestCallScreeningRole.isEnabled = !screeningHeld
        btnRequestCallScreeningRole.alpha = if (screeningHeld) 0.55f else 1f
        btnRequestDialerRole.isEnabled = !dialerHeld
        btnRequestDialerRole.alpha = if (dialerHeld) 0.55f else 1f
    }

    private fun requestSmsRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            requestRole(RoleManager.ROLE_SMS, "Android will ask you to switch the default messaging app.")
            return
        }

        startActivity(Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
            putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
        })
    }

    private fun requestCallScreeningRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "Call screening role requests need Android 10 or newer.", Toast.LENGTH_SHORT).show()
            return
        }
        requestRole(RoleManager.ROLE_CALL_SCREENING, "Android will ask you to enable live call screening for this app.")
    }

    private fun requestCallRedirectionRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, R.string.role_redirection_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        requestRole(RoleManager.ROLE_CALL_REDIRECTION, getString(R.string.role_redirection_toast))
    }

    private fun requestDialerRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "Default dialer role requests need Android 10 or newer on this build.", Toast.LENGTH_SHORT).show()
            return
        }
        requestRole(RoleManager.ROLE_DIALER, "Android will ask you to switch the default phone app to MoMoGuard.")
    }

    private fun requestRole(role: String, toastMessage: String) {
        val roleManager = getSystemService(RoleManager::class.java)
        if (roleManager == null || !roleManager.isRoleAvailable(role)) {
            Toast.makeText(this, "This Android version does not expose that role on the device.", Toast.LENGTH_SHORT).show()
            return
        }
        if (roleManager.isRoleHeld(role)) {
            renderRoleState()
            return
        }
        Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
        roleRequestLauncher.launch(roleManager.createRequestRoleIntent(role))
    }

    private fun injectTestMessage() {
        val senderInput = etTestSender.text?.toString()?.trim().orEmpty()
        val body = etTestMessage.text?.toString()?.trim().orEmpty()
        if (senderInput.isBlank() || body.isBlank()) {
            Toast.makeText(this, "Add a sender and a message body first.", Toast.LENGTH_SHORT).show()
            return
        }

        val canonicalAddress = PhoneDirectory.findContact(this, senderInput)?.address ?: senderInput
        val displayName = PhoneDirectory.displayName(this, canonicalAddress)
        btnInjectTestMessage.isEnabled = false
        btnInjectTestMessage.text = "Injecting..."

        Thread {
            val workerAnalyzer = MomoGuardAnalyzer(applicationContext)
            try {
                val outcome = runCatching {
                    val analysis = MessageRiskResolver.analyze(workerAnalyzer, body)
                    val timestamp = System.currentTimeMillis()
                    val pattern = GuardPatternDetector.patternForIncomingMessage(
                        applicationContext,
                        canonicalAddress,
                        timestamp,
                        analysis
                    )
                    val storedMessage = GuardMessage(
                        id = timestamp,
                        timestamp = timestamp,
                        sender = displayName,
                        address = canonicalAddress,
                        body = body,
                        direction = MessageDirection.Incoming,
                        label = analysis.label,
                        score = analysis.score,
                        tags = analysis.tags + listOfNotNull(pattern?.detail),
                        simulated = true
                    )
                    GuardStore.saveIncomingMessage(applicationContext, storedMessage)
                    GuardAlertDispatcher.dispatchIncomingMessageAlert(
                        applicationContext,
                        storedMessage,
                        analysis,
                        pattern
                    )
                    analysis
                }

                runOnUiThread {
                    btnInjectTestMessage.isEnabled = true
                    btnInjectTestMessage.text = "Inject into inbox"
                    outcome
                        .onSuccess { analysis ->
                            renderAll()
                            etTestMessage.setText("")
                            switchPage(HomePage.Messages)
                            if (analysis.label == RiskLabel.Safe) {
                                openThread(canonicalAddress)
                            }
                            Toast.makeText(
                                this,
                                "Test message delivered to $displayName as ${analysis.label.displayName.lowercase(Locale.US)}.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .onFailure {
                            Toast.makeText(this, "Unable to inject the test message right now.", Toast.LENGTH_SHORT).show()
                        }
                }
            } finally {
                workerAnalyzer.close()
            }
        }.start()
    }

    private fun isRoleHeld(role: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return when (role) {
                RoleManager.ROLE_SMS -> Telephony.Sms.getDefaultSmsPackage(this) == packageName
                RoleManager.ROLE_DIALER -> getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
                else -> false
            }
        }
        val roleManager = getSystemService(RoleManager::class.java) ?: return false
        return roleManager.isRoleAvailable(role) && roleManager.isRoleHeld(role)
    }

    private fun renderPermissionBadge(view: TextView, granted: Boolean, grantedText: String, missingText: String) {
        view.text = if (granted) grantedText else missingText
        view.setBackgroundResource(if (granted) R.drawable.bg_pill_safe else R.drawable.bg_pill_warning)
        view.setTextColor(color(if (granted) R.color.guard_safe else R.color.guard_warning))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequestCode) {
            renderPermissionState()
            tvStatus.text = if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                "Calls, messages, and quiet protection are fully available inside the app."
            } else {
                "MoMoGuard works best when inbox, compose, call history, and contacts access are granted."
            }
        }
    }

    private fun contactAvatar(initials: String, backgroundColor: Int): TextView {
        return TextView(this).apply {
            text = initials
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.white))
            textSize = 14f
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(backgroundColor)
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
    }

    private fun circleIconButton(iconRes: Int, tintRes: Int, onClick: () -> Unit): MaterialButton {
        return MaterialButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            minWidth = 0
            minHeight = 0
            insetTop = 0
            insetBottom = 0
            icon = ContextCompat.getDrawable(this@MainActivity, iconRes)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = ContextCompat.getColorStateList(this@MainActivity, tintRes)
            setBackgroundResource(R.drawable.bg_icon_button)
            setOnClickListener { onClick() }
        }
    }

    private fun statCard(label: String, value: String, valueColorRes: Int): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundResource(R.drawable.bg_card)
            addView(TextView(this@MainActivity).apply {
                text = value
                textSize = 24f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(valueColorRes))
            })
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

    private fun alertRow(title: String, detail: String, label: RiskLabel): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundResource(backgroundFor(label))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(colorFor(label)))
            })
            addView(TextView(this@MainActivity).apply {
                text = detail
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

    private fun emptyState(message: String): TextView {
        return TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(color(R.color.guard_text_muted))
            setPadding(dp(8), dp(18), dp(8), dp(8))
        }
    }

    private fun backgroundFor(label: RiskLabel): Int {
        return when (label) {
            RiskLabel.Safe -> R.drawable.bg_result_safe
            RiskLabel.Watch -> R.drawable.bg_result_warning
            RiskLabel.Danger -> R.drawable.bg_result_danger
        }
    }

    private fun colorFor(label: RiskLabel): Int {
        return when (label) {
            RiskLabel.Safe -> R.color.guard_safe
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Danger -> R.color.guard_danger
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestedPermissions(): List<String> {
        return buildList {
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.READ_CALL_LOG)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add(Manifest.permission.ANSWER_PHONE_CALLS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
