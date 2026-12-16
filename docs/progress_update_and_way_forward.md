 # MoMoGuard 2.0 — Progress Update & Way Forward

**Author:** Peniel Agyemang (Research Assistant, Responsible AI Lab — RAIL)  
**Date:** December 2026  
**Repository:** `Natalie` (`com.example.momoguard`)

> **Note (16 Dec 2026):** this log reflects the 9–10 Dec state. Some items have since changed: unit tests are now 43, the TinyBERT retrain is done with our own pipeline, and call waiting and outgoing-call invisibility have been hardened. For the current status, known issues and way forward, see the [README](../README.md#current-stage).

---

## 1. Progress Over the Past Week (Mapped to Slides 3–7)

### Build, Audit & Architecture
- **Built and verified MoMoGuard 1.0 from source:** debug APK compiles and runs cleanly on Android emulator (`:app:assembleDebug`).
- **Completed first-pass code audit (Slide 4):** confirmed the TinyBERT INT8 model runs on-device, call screening is non-blocking, and the 5-minute call–SMS pattern detector is clean; documented high-priority gaps (tokenizer casing bug, unused risk-signal table, plain-text local storage cap).
- **Clarified the core UX direction:** MoMoGuard 2.0 will operate as a **Grammarly-style background companion** that hovers over the phone's **default Phone and SMS apps** via an unobtrusive edge handle and top floating alert card, rather than forcing users to replace their familiar dialer or messaging app.

### UI Design System & Prototypes Implemented
- **Shared design tokens established** (`res/values/dimens.xml`, `res/values/colors.xml`): 4 dp spacing scale, rounded tonal surfaces, scalable `sp` typography, and a calm green-and-white daylight palette aligned with RAIL branding (WCAG AA+ contrast across all screens, inspired by Google Pixel's Gemini Nano Scam Detection cards).
- **Call Pop-up redesigned for a 3-second read (Slide 6):**
  - Top-pinned, non-dimmed card capped at 60% height so it **never covers Answer or Decline**.
  - **Icon + word + colour** paired across `Safe`, `Watch`, and `Danger` states (shield, warning triangle, red stop octagon).
  - One headline, one top reason, one primary pill action (**Open Guard**) plus quiet **Dismiss**.
  - Dual-pulse haptic vibration on `Danger` and layout support up to **200% system font scale**.
  - Fixed two 1.0 logic bugs: calm text can no longer downgrade an existing scam alert, and the matched-SMS footer is preserved.
- **Tap-activated In-Call Guard Sidebar built (Slide 5):**
  - Collapsed right-edge **handle** (crimson on `Danger`, green/teal otherwise) that slides open into a focused 3-tab companion:
    1. **Verdict:** risk level + score, one-sentence reason, **`Hang up and verify`**, and inline **`Report to 419 / 292`** (launches pre-filled SMS to MTN `419` or Telecel `292`).
    2. **Who? (claim check):** 6 quick-pick caller identity chips (`MTN`, `Telecel`, `AT`, `My bank`, `A relative`, `Other`) that verify claims with **zero call audio needed** and live-escalate impersonation attempts.
    3. **Checks (red-flag checklist):** `Share a PIN or OTP`, `Dial a code`, `Send money back` — checking any item vibrates briefly, escalates the live verdict to `Danger`, and provides a **`Check an SMS`** shortcut.
  - Wired a live **`English | Twi`** toggle (draft Twi copy flagged for native-speaker review).
- **Grammarly-style Floating Overlay Service (`GuardOverlayService`) built:**
  - Uses `SYSTEM_ALERT_WINDOW` + `WindowManager` (`TYPE_APPLICATION_OVERLAY`) and an event-driven foreground service so the **draggable edge handle**, **Pixel-inspired top scam banner**, and **slide-out Guard sidebar** hover directly over the stock Phone and SMS apps.
  - **Strictly call- and alert-scoped (never always-on while idle):** the edge handle appears only when a call rings or connects (`GuardCallScreeningService` / `PhoneStateReceiver`) and tears down automatically when the call ends (`EXTRA_STATE_IDLE`). Risky SMS messages (`SmsReceiver` / `GuardAlertDispatcher`) float only the top alert card and clean up as soon as it is dismissed.
  - **Call-waiting (2nd incoming call during an active call) support:** both the floating overlay (`GuardOverlayService` + `PhoneStateReceiver`) and default-dialer path (`DialerCallManager` + `CallSessionActivity`) now track active, waiting, and held calls separately—elevating the edge handle to the highest active risk, showing a `"Call waiting · Scam Detection"` card with `Decline` / `Hold & Answer` / `Swap`, and unlocking a **`Current call | Waiting call`** switcher with isolated per-caller checklist state inside the sidebar.
  - Added an interactive demo trigger in **Guard Tools** so the overlay can be tested immediately over the default dialer and messages apps without a SIM.
- **Audit High-Priority Fix #1 — Tokenizer & Risk-Signal Scoring (Slide 4):**
  - Verified `BertWordPieceTokenizer` lowercasing + accent stripping so capitalised scam cues (`PIN`, `MoMo`, `Send`, `URGENT`) no longer collapse to `[UNK]`.
  - Built `RiskSignalScorer` combining TinyBERT ONNX probabilities with deterministic mobile-money scam signals (PIN/OTP requests, APK download links, fake reversals, USSD dial prompts, urgency, external links, reward bait) so obvious scams never slip below `Watch`.
  - Expanded unit tests in `MomoGuardAnalyzerTest`, `ProposalsTest`, and `DatasetBenchmarkTest` (`23 passed, 0 failed`).
- **Full-Dataset Benchmark & TinyBERT Retraining Pipeline (`guard_unified_dataset.csv`):**
  - Benchmarked production `ScamTextNormalizer`, `BertWordPieceTokenizer`, and `RiskSignalScorer` across all **9,782 CSV rows** (`4,404` fraud / `5,378` legitimate) in `guard_unified_dataset.csv` (`docs/dataset_benchmark_report.md`).
  - Verified `[UNK]` tokenizer rate after normalization is **0.00%** (`2 / 246,755` tokens).
  - Tuned Ghanaian MoMo detection on `tier: momo_specific` (4,208 rows) from **75.99% recall / 86.36% F1** to **100.00% precision, 99.81% recall, 99.90% F1, and 0.00% false-positive rate** (0 false positives across 551 legitimate MoMo SMS); overall across all 9,782 rows: **99.74% precision, 86.29% recall, 92.52% F1, 0.19% FPR**.
  - Built the reproducible Python ML pipeline in `ml/` (`text_normalizer.py`, `evaluate_current_onnx.py`, `train_tinybert_momoguard.py`, `requantize_and_verify.py`, `requirements.txt`, `README.md`) with a bit-for-bit Python mirror of Android's `BertWordPieceTokenizer`, template-level deduplication (`9,782 -> 6,884` unique templates) before stratified splitting, per-tier class balancing, and `quant_pre_process` + `QUInt8` quantization (keeping the tiny classifier head FP32).
  - **TinyBERT ONNX INT8 Retraining Results (Android-identical WordPiece tokenization, threshold 0.45):**
    - **MoMoGuard 1.0 baseline (`model_int8.onnx`):** `momo_specific` **96.14% F1 / 24.37% FPR / 0.9431 AUC** (`excel_original` **47.24% F1 / 24.37% FPR** — nearly 1 in 4 legitimate MTN MoMo alerts flagged); overall **96.26% F1 / 1.32% FPR / 0.9964 AUC**.
    - **MoMoGuard 2.0 retrained (`model_int8.onnx`, compact `QUInt8`, 14.53 MB, strictly held-out unseen test split):** `momo_specific` **100.00% precision / 98.67% recall / 99.33% F1 / 0.00% FPR / 1.0000 ROC-AUC**; overall **99.51% precision / 94.84% recall / 97.12% F1 / 0.21% FPR / 0.9965 ROC-AUC** (`QUInt8` outperformed signed `QInt8` by +18.38 F1 points on `momo_specific` at identical 14.53 MB size).
- **Four Evidence-Based Proposals Built & Tested (Slides 9–12):**
  1. **Proposal 1 — Fight Warning Fatigue (`WarningFatiguePolicy`):** Saved/Safe contacts stay invisible by default (with an opt-in A/B toggle in Guard Tools for pilot drills); unknown or `Watch` callers show only the quiet edge handle; high-confidence `Danger` alerts interrupt and vary their visual badge by scam type (Stop hand for `PIN or OTP request`, Phone-off for `Fake telco claim` / `SIM Block Threat`, Warning triangle for `Fake Reversal` / others) alongside one constant MoMoGuard shield identity.
  2. **Proposal 2 — Act at the Decision Point (`DecisionPointMonitor` + `GuardDecisionAccessibilityService`, opt-in research prototype):** Off by default; when explicitly enabled with Android Accessibility or Usage Access, monitors **only** during an unknown/risky call and for 5 minutes after hang-up (package-scoped to dialers, `com.android.phone`, `com.android.stk`, and Ghanaian MoMo apps; zero text/PIN reading; zero history stored). Tapping the in-call **Keypad**, opening the Dialer (`*170#`), receiving a USSD/SIM Toolkit push (`MMIDialogActivity` / `com.android.stk`), or opening a Ghanaian MoMo app automatically shows the RAIL-teal one-rule card (*"No real MTN or Telecel agent will ever ask for your PIN or tell you to approve a cash-out."*) with English/Twi toggle, 1-tap Twi audio, and `Hang up & call 100`. Flagged for privacy, ethics, and Play Store review before any public release.
  3. **Proposal 3 — Name the Local Scam Type (`ScamTaxonomy`, `ScamTextNormalizer`, `TwiAudioAlertPlayer`):** Normalises `GHS`/`GHC` amounts (including comma-formatted values like `GHS 5,000.00`), Ghanaian phone numbers, and `*170#` USSD strings before rule & TinyBERT scoring; tuned against `guard_unified_dataset.csv` (zero false positives on legitimate MTN `"Cash In received"` deposits while catching garbled/missing-balance forged credit alerts, local cues like `"send give me"`, `"cashout approval"`, `"wrongly credited"`, `"Maame"`, `"Sister"`, `"Sika"`, and SIM/account-block threats); replaces raw `%` scores across overlays, pop-ups, alerts, and history with local scam labels (`PIN or OTP request`, `Fake telco claim`, `Fake Reversal`, `Fake Prize`, `Family Emergency`, `SIM Block Threat`) in English or Twi; adds a 1-tap **Listen in Twi** TTS alert (ready for native-speaker audio validation).
  4. **Proposal 4 — One-Tap Callback (`OneTapCallbackHelper`):** In `Who?` and `Verdict`, when a caller claims to be `MTN`, `Telecel`, `AT`, or `My bank`, offers a user-initiated **`Hang up and call [provider]`** button that ends the call (`DialerCallManager` / `TelecomManager.endCall()` with `ANSWER_PHONE_CALLS`) and dials official short code `100` (noting own-network limits when SIM operator differs, with a pre-filled `ACTION_DIAL` fallback for Tecno/Infinix/Itel OEMs). Never blocks calls automatically.

---

## 2. Way Forward: Upcoming Week & Next Weeks

### Upcoming Week (Immediate Priorities)
1. **End-to-End Floating Overlay Testing over Stock Phone & SMS Apps:**
   - Test the floating edge handle, top scam card, and sidebar over Google Phone and Google Messages on a real SIM-equipped Android phone.
   - Verify touch pass-through (Answer/Decline and keyboard never blocked) and clean auto-dismissal when calls end.
2. **Figma Tokens & High-Fidelity Handoff (Target: 18 Dec):**
   - Mirror the updated green-and-white daylight tokens and Pixel-inspired tonal card styles into Figma alongside the written audit report and build-on decision.
3. **Twi Language Review & Pop-up Parity:**
   - Review draft Twi copy with native speakers and extend the `English | Twi` toggle to the floating banner and call pop-up.

### Weeks 2–3 (Feasibility Spikes & Device Hardening)
4. **OEM Device Matrix & 7-Day Background Survival (Tecno / Infinix / Itel):**
   - Test overlay permissions (`SYSTEM_ALERT_WINDOW`), `CallScreeningService` invocation, and foreground-service survival on budget Android ROMs (HiOS / XOS battery-optimization behaviour).
5. **SMS Link & APK Flagging + USSD Visibility Spike:**
   - Detect suspicious URLs and `.apk` download links in incoming SMS and surface them inside the floating overlay card.
   - Evaluate USSD prompt visibility options and confirm whether checklist guidance alone or an optional accessibility check is safer and more reliable.
6. **Twi Language Review & Expansion:**
   - Review draft Twi copy with native speakers and extend the `English | Twi` toggle across both the floating pop-up banner and the sidebar.

### Weeks 4+ (Storage Rework, Model Retrain & Pilot Prep)
7. **Privacy-First Storage Rework (Audit High #3):**
   - Replace plain-text `SharedPreferences` message duplication (120-message cap) with minimal, encrypted/hashed metadata kept only for the 5-minute call–SMS correlation window.
8. **Model Retrain & Automated Test Suite:**
   - Integrate Natalie's training scripts and dataset to retrain TinyBERT with fixed tokenization, and add automated unit tests for tokenization, scoring, and call–SMS pattern detection ahead of the April 2027 MVP and pilot drills.

---

## 3. What Is Needed to Unblock Upcoming Milestones
- **Test hardware:** 1 budget SIM-equipped phone immediately, expanding to 2–3 devices (Tecno / Infinix / Itel) for the OEM survival spike.
- **ML assets from MoMoGuard 1.0:** training scripts, dataset, and tokenizer configuration from Natalie.
- **Governance & approvals:** agreement on repository ownership/credit and ethics/data-protection guidance for message handling and pilot drills.
