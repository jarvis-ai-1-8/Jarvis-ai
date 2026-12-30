package ai.skydive.agent.capabilities

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.permissions.PermissionChecker
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ContactMatch(
    val name: String,
    val number: String,
    val normalizedNumber: String,
    val matchedBy: String
)

data class ContactAliasEntry(
    val alias: String,
    val contactName: String,
    val phoneNumber: String
)

data class CallActionResult(
    val ok: Boolean,
    val needsConfirmation: Boolean,
    val contactName: String,
    val phoneNumber: String,
    val prompt: String,
    val detail: String,
    val candidates: List<ContactMatch> = emptyList()
)

data class WhatsAppActionResult(
    val ok: Boolean,
    val needsConfirmation: Boolean,
    val sent: Boolean,
    val contactName: String,
    val phoneNumber: String?,
    val message: String,
    val prompt: String,
    val detail: String
)

data class SmsActionResult(
    val ok: Boolean,
    val needsConfirmation: Boolean,
    val sent: Boolean,
    val phoneNumber: String,
    val message: String,
    val prompt: String,
    val detail: String
)

/**
 * Real Android Contacts, Calls, WhatsApp, and SMS hub.
 * - Never hallucinates phone numbers; resolves via saved family/nickname aliases first,
 *   then ContactsContract.CommonDataKinds.Phone.
 * - Strict safety gate: calling directly (ACTION_CALL), tapping WhatsApp Send, or sending
 *   SMS via SmsManager ALWAYS requires explicit `confirmed = true`.
 */
object ContactsAndCommsHub {

    private const val PREFS_ALIASES = "skydive_contact_aliases"
    private const val KEY_ALIAS_MAP = "alias_map_json"
    private val json = Json { ignoreUnknownKeys = true }

    private val RELATIONSHIP_SYNONYMS = mapOf(
        "father" to listOf("father", "dad", "papa", "daddy", "baba", "buba", "buwa", "pitaji", "pita", "पापा", "पिताजी", "पिता", "डैड", "बुवा", "बुबा"),
        "mother" to listOf("mother", "mom", "mummy", "mum", "mommy", "mama", "maa", "ma", "ammi", "aama", "माँ", "मां", "मॉम", "मम्मी", "माताजी", "आमा"),
        "brother" to listOf("brother", "bro", "bhai", "bhaiya", "daju", "दाजु", "भाई", "भैया"),
        "sister" to listOf("sister", "sis", "didi", "behen", "bahini", "बहिनी", "दीदी", "बहन"),
        "wife" to listOf("wife", "wifey", "biwi", "पत्नी"),
        "husband" to listOf("husband", "hubby", "pati", "पति"),
        "home" to listOf("home", "ghar", "घर")
    )

    internal fun canonicalAliasKey(raw: String): String {
        val norm = raw.trim().lowercase(Locale.US)
            .removePrefix("my ")
            .removePrefix("mere ")
            .removePrefix("meri ")
            .removePrefix("मेरे ")
            .removePrefix("मेरी ")
            .trim()
        for ((canonical, variants) in RELATIONSHIP_SYNONYMS) {
            if (norm == canonical || norm in variants) return canonical
        }
        return norm
    }

    @Synchronized fun saveAlias(context: Context, alias: String, contactName: String, phoneNumber: String): ContactAliasEntry {
        val key = canonicalAliasKey(alias)
        require(key.isNotBlank()) { "Please provide a nickname or relationship like 'father' or 'mom'." }
        val cleanNum = if (phoneNumber.isBlank()) "" else requireNotNull(ImportantContacts.number(phoneNumber)) {
            "Enter a phone number with 7 to 15 digits."
        }
        require(cleanNum.isNotBlank() || contactName.isNotBlank()) {
            "Please include a contact name or phone number for '$alias'."
        }

        val current = loadAliasMap(context).toMutableMap()
        val entry = ContactAliasEntry(
            alias = key,
            contactName = contactName.trim().ifBlank { alias.trim() },
            phoneNumber = cleanNum
        )
        current[key] = entry
        persistAliasMap(context, current)
        return entry
    }

    fun listAliases(context: Context): List<ContactAliasEntry> =
        loadAliasMap(context).values.sortedBy { it.alias }

    @Synchronized fun deleteAlias(context: Context, alias: String): Boolean {
        val key = canonicalAliasKey(alias)
        val current = loadAliasMap(context).toMutableMap()
        val removed = current.remove(key) != null || current.remove(alias.trim().lowercase(Locale.US)) != null
        if (removed) persistAliasMap(context, current)
        return removed
    }

    fun findContacts(context: Context, query: String, limit: Int = 6): List<ContactMatch> {
        val raw = query.trim()
        if (raw.isEmpty()) return emptyList()
        val cappedLimit = limit.coerceIn(1, 20)

        // 1. Direct phone number provided?
        val spoken = if (raw.startsWith("+") && raw.drop(1).all { it.isDigit() || it in " -()" }) raw else SpokenNumberNormalizer.extractPhoneDigits(raw)
        if (spoken.count { it.isDigit() } in 7..15) return listOf(ContactMatch(spoken, spoken, normalizeDigits(spoken), "spoken_number"))
        val digitsOnly = normalizeDigits(raw)
        if (digitsOnly.length >= 7 && raw.all { it.isDigit() || it in setOf('+', '-', ' ', '(', ')') }) {
            return listOf(
                ContactMatch(
                    name = raw,
                    number = raw,
                    normalizedNumber = digitsOnly,
                    matchedBy = "direct_number"
                )
            )
        }

        val results = ArrayList<ContactMatch>(cappedLimit)
        val seenNumbers = HashSet<String>()

        // 2. Check saved user alias map first ("father" / "dad" / "papa" / "पापा")
        val aliasKey = canonicalAliasKey(raw)
        val aliasEntry = loadAliasMap(context)[aliasKey]
        if (aliasEntry != null) {
            if (aliasEntry.phoneNumber.isNotBlank()) {
                val validated = ImportantContacts.number(aliasEntry.phoneNumber) ?: return emptyList()
                val normNum = normalizeDigits(validated)
                return listOf(
                    ContactMatch(
                        name = aliasEntry.contactName,
                        number = validated,
                        normalizedNumber = normNum,
                        matchedBy = "saved_alias:$aliasKey"
                    )
                )
            } else if (aliasEntry.contactName.isNotBlank()) {
                // Resolve saved contact name against ContactsContract
                queryContactsContract(context, listOf(aliasEntry.contactName), cappedLimit, seenNumbers, results, "alias_contact")
            }
        }

        if (results.size >= cappedLimit) return results.take(cappedLimit)

        // 3. Query Android ContactsContract if READ_CONTACTS is granted
        if (!PermissionChecker.hasPermission(context, Manifest.permission.READ_CONTACTS)) {
            return results
        }

        val searchTerms = buildList {
            add(raw.trim())
            val stripped = raw.trim().lowercase(Locale.US)
                .removePrefix("my ").removePrefix("mere ").removePrefix("meri ").trim()
            if (stripped.isNotEmpty() && stripped != raw.lowercase(Locale.US)) add(stripped)
            RELATIONSHIP_SYNONYMS[aliasKey]?.forEach { add(it) }
        }.distinct()

        queryContactsContract(context, searchTerms, cappedLimit, seenNumbers, results, "contacts")
        return results.take(cappedLimit)
    }

    fun callContact(
        context: Context,
        queryOrNumber: String,
        confirmed: Boolean,
        speakerphone: Boolean = AutomationSettings.isCallSpeakerphoneDefault(context)
    ): CallActionResult {
        val trimmed = queryOrNumber.trim()
        if (trimmed.isEmpty()) {
            return CallActionResult(
                ok = false,
                needsConfirmation = false,
                contactName = "",
                phoneNumber = "",
                prompt = "",
                detail = "Tell me who you'd like to call."
            )
        }

        val matches = findContacts(context, trimmed, limit = 5)
        if (matches.isEmpty()) {
            val permHint = if (!AutomationSettings.isBuildSupported()) {
                " Save a quick alias in Automation Studio or tell me the number."
            } else if (!PermissionChecker.hasPermission(context, Manifest.permission.READ_CONTACTS)) {
                " Turn on Contacts permission, save an alias, or tell me the number."
            } else {
                " You can also teach me with \"remember my $trimmed is <name or number>\"."
            }
            return CallActionResult(
                ok = false,
                needsConfirmation = false,
                contactName = trimmed,
                phoneNumber = "",
                prompt = "",
                detail = "I couldn't find \"$trimmed\" in your saved aliases or contacts.$permHint"
            )
        }

        // If multiple distinct contacts match (and none was an exact alias/exact-name match), ask user to pick
        val exactMatch = matches.singleOrNull {
            it.matchedBy.startsWith("saved_alias") ||
                it.matchedBy == "direct_number" ||
                stripDisplayDecorations(it.name).equals(stripDisplayDecorations(trimmed), ignoreCase = true)
        }
        if (exactMatch == null && matches.size > 1) {
            val names = matches.take(3).joinToString(", ") { "${it.name} (${it.number})" }
            return CallActionResult(
                ok = true,
                needsConfirmation = true,
                contactName = trimmed,
                phoneNumber = "",
                prompt = "Which one should I call: $names?",
                detail = "Multiple contacts matched \"$trimmed\". Please choose one.",
                candidates = matches
            )
        }

        val target = exactMatch ?: matches.first()
        val telUri = Uri.parse("tel:${Uri.encode(target.number)}")
        val directCallAllowed = AutomationSettings.isEnabled(context, AutomationFeature.DIRECT_CALLS_SMS) &&
            PermissionChecker.hasPermission(context, Manifest.permission.CALL_PHONE)

        // Play-safe mode or Direct Calls toggle OFF -> always open standard ACTION_DIAL (user taps Call)
        if (!directCallAllowed) {
            val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
                if (speakerphone) putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            SkydiveAccessibilityService.markExpectedTransition(null, 3000L)
            val opened = runCatching {
                context.startActivity(dialIntent)
                true
            }.getOrDefault(false)
            val reasonHint = when {
                !AutomationSettings.isBuildSupported() -> "tap Call to connect (Play-safe dialer)."
                !AutomationSettings.isEnabled(context, AutomationFeature.DIRECT_CALLS_SMS) -> "tap Call to connect (Direct Calls toggle is off)."
                else -> "tap the green Call button (or enable Phone Call permission for direct calling)."
            }
            return CallActionResult(
                ok = opened,
                needsConfirmation = false,
                contactName = target.name,
                phoneNumber = target.number,
                prompt = "",
                detail = if (opened) {
                    "Opened the dialer for ${target.name} — $reasonHint"
                } else {
                    "Couldn't open the phone dialer right now."
                }
            )
        }

        // Safety gate: never place a live call without explicit confirmed = true.
        // Do NOT launch ACTION_DIAL before confirmation when direct calling is available —
        // otherwise the OS Dialer covers DeepDive and hides the "Call Now" confirmation sheet!
        if (!confirmed) {
            return CallActionResult(
                ok = true,
                needsConfirmation = true,
                contactName = target.name,
                phoneNumber = target.number,
                prompt = "Call ${target.name} (${target.number})? Say “yes, call now” or tap Call Now.",
                detail = "Ready to call ${target.name} (${target.number}). Say “yes, call now” or tap Call Now."
            )
        }

        val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
            if (speakerphone) putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        SkydiveAccessibilityService.markExpectedTransition(null, 3000L)
        val launched = runCatching {
            context.startActivity(callIntent)
            true
        }.getOrDefault(false)
        return CallActionResult(
            ok = launched,
            needsConfirmation = false,
            contactName = target.name,
            phoneNumber = target.number,
            prompt = "",
            detail = if (launched) {
                if (speakerphone) "Calling ${target.name} on speaker now." else "Calling ${target.name} now."
            } else {
                "Couldn't start the call right now."
            }
        )
    }

    /**
     * Play-safe user-initiated message draft launcher (zero Accessibility / SEND_SMS required).
     * Works identically in Play Store, Voice Lite, and Sideload editions.
     */
    fun openSocialMessageDraft(
        context: Context,
        appKey: String,
        recipient: String,
        message: String
    ): WhatsAppActionResult {
        val cleanMsg = message.trim()
        val cleanApp = appKey.trim().lowercase(Locale.US)
        if (cleanMsg.isEmpty()) {
            return WhatsAppActionResult(false, false, false, recipient, null, "", "", "Please type a message first.")
        }
        if (cleanApp == "whatsapp") {
            return whatsappMessage(context, recipient, cleanMsg, sendNow = false, confirmed = false)
        }
        if (cleanApp == "sms") {
            val resolved = uniqueRecipient(context, recipient) ?: return WhatsAppActionResult(false, false, false, recipient, null, cleanMsg, "", "Give me one exact contact or number.")
            val phone = resolved?.number ?: recipient.trim()
            val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}")).apply {
                putExtra("sms_body", cleanMsg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching { context.startActivity(smsIntent); true }.getOrDefault(false)
            return WhatsAppActionResult(
                ok = opened,
                needsConfirmation = false,
                sent = false,
                contactName = resolved?.name ?: phone,
                phoneNumber = phone,
                message = cleanMsg,
                prompt = "",
                detail = if (opened) "Opened Messages draft for ${resolved?.name ?: phone} — tap Send." else "Couldn't open Messages."
            )
        }

        val (label, candidates) = when {
            cleanApp.contains("messenger") -> "Messenger" to listOf("com.facebook.orca", "com.facebook.mlite")
            cleanApp.contains("insta") -> "Instagram" to listOf("com.instagram.android", "com.instagram.lite")
            cleanApp.contains("telegram") -> "Telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web")
            else -> cleanApp.replaceFirstChar { it.uppercase() } to emptyList()
        }
        val pm = context.packageManager
        val targetPkg = candidates.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, cleanMsg)
            if (targetPkg != null) setPackage(targetPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val shared = runCatching { context.startActivity(shareIntent); true }.getOrDefault(false)
        if (shared) {
            return WhatsAppActionResult(
                ok = true, needsConfirmation = false, sent = false,
                contactName = recipient, phoneNumber = null, message = cleanMsg,
                prompt = "",
                detail = "Opened $label share draft — pick $recipient and tap Send."
            )
        }
        val chooser = Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, cleanMsg)
            },
            "Send to $recipient via $label"
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(chooser); true }.getOrDefault(false)
        return WhatsAppActionResult(
            ok = ok, needsConfirmation = false, sent = false,
            contactName = recipient, phoneNumber = null, message = cleanMsg,
            prompt = "",
            detail = if (ok) "Ready to share your message to $recipient." else "Couldn't open a messaging app."
        )
    }

    fun whatsappMessage(
        context: Context,
        contactOrNumber: String,
        message: String,
        sendNow: Boolean,
        confirmed: Boolean,
        reviewedRecipient: String? = null
    ): WhatsAppActionResult {
        val targetQuery = contactOrNumber.trim()
        val cleanMsg = message.trim()
        if (targetQuery.isEmpty()) {
            return WhatsAppActionResult(
                ok = false, needsConfirmation = false, sent = false,
                contactName = "", phoneNumber = null, message = cleanMsg,
                prompt = "", detail = "Tell me who to message on WhatsApp."
            )
        }

        fun fail(reason: String) = WhatsAppActionResult(false, false, false, targetQuery, null, cleanMsg, "", reason)
        if (cleanMsg.isBlank()) return fail("What should the message say?")
        val resolved = uniqueRecipient(context, targetQuery)
            ?: return fail("I couldn't identify one contact. Give me the full name or number with country code.")
        val waPkg = resolveInstalledWhatsAppPackage(context) ?: return fail("WhatsApp isn't installed.")
        if (ai.skydive.agent.core.JarvisPolicy.protected(context, waPkg)) return fail("WhatsApp is protected.")
        val tm = runCatching { context.getSystemService(android.telephony.TelephonyManager::class.java) }.getOrNull()
        val region = tm?.networkCountryIso?.takeIf { it.length == 2 }
            ?: tm?.simCountryIso?.takeIf { it.length == 2 }
            ?: java.util.Locale.getDefault().country.takeIf { it.length == 2 }
            ?: ""
        val number = normalizeToE164(resolved.number, defaultRegionIso = region, context = context)
            ?: return fail("Please include the country code (like +1, +44, +977, +91) for ${resolved.name}.")
        if (sendNow && !confirmed) return WhatsAppActionResult(true, true, false, resolved.name, number, cleanMsg,
            "Send \"$cleanMsg\" to ${resolved.name} ($number) on WhatsApp?", "Check the recipient and message before sending.")
        val uri = Uri.Builder().scheme("https").authority("api.whatsapp.com").path("send")
            .appendQueryParameter("phone", number.removePrefix("+")).appendQueryParameter("text", cleanMsg).build()
        SkydiveAccessibilityService.markExpectedTransition(waPkg, 3500L)
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(waPkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isFailure) return fail("Couldn't open WhatsApp.")
        if (sendNow && confirmed && AutomationSettings.isEnabled(context, AutomationFeature.MESSENGER_AUTOMATION)) {
            val svc = SkydiveAccessibilityService.instance
            if (svc != null && svc.awaitPackageReadyBlocking(waPkg, 2_000L)) {
                // The package may have opened the previous conversation while loading the new one.
                val deadline = android.os.SystemClock.elapsedRealtime() + 1500L
                val recipient = reviewedRecipient?.takeIf(String::isNotBlank) ?: resolved.name
                while (android.os.SystemClock.elapsedRealtime() < deadline &&
                    !ai.skydive.agent.core.JarvisPolicy.sleeping &&
                    SkydiveAccessibilityService.foregroundPackage() == waPkg) {
                    val tree = runCatching { svc.captureUiTree(120, fullLabels = cleanMsg.length > 160, updateActionCache = false) }.getOrNull() ?: break
                    val commands = ai.skydive.agent.automation.ScreenCommands
                    val field = commands.verifiedComposer(tree, waPkg, recipient) ?: commands.verifiedComposer(tree, waPkg, number)
                    if (field != null && field.label == cleanMsg) {
                        val sendRes = svc.clickSendButtonReliable(expectedDraft = cleanMsg, expectedPackage = waPkg, expectedEpoch = tree.epochId)
                        if (sendRes.ok) return WhatsAppActionResult(true, false, true, recipient, number, cleanMsg, "",
                            "Tapped Send for $recipient on WhatsApp. Delivery isn't confirmed.")
                        if (sendRes.method != "click_send") break
                    }
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) break
                    svc.waitForWindowChange(100L)
                }
            }
        }
        return WhatsAppActionResult(true, false, false, resolved.name, number, cleanMsg, "",
            "Opened WhatsApp with your draft for ${resolved.name}. Tap Send to finish.")
    }

    internal fun stripDisplayDecorations(raw: String): String =
        raw.replace(Regex("""[\p{So}\p{Cn}\uFE0F\u200D]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    internal fun canonicalPhoneDedupKey(rawOrDigits: String): String {
        val trimmed = rawOrDigits.trim()
        val digits = normalizeDigits(trimmed)
        return when {
            trimmed.startsWith("+") && digits.length in 7..15 -> "+$digits"
            trimmed.startsWith("00") && digits.length in 9..17 -> "+${digits.removePrefix("00")}"
            digits.length >= 10 -> digits.takeLast(10)
            else -> digits
        }
    }

    internal fun numbersMatch(a: String, b: String): Boolean {
        val ka = canonicalPhoneDedupKey(a)
        val kb = canonicalPhoneDedupKey(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        if (ka == kb) return true
        if (ka.startsWith("+") && kb.startsWith("+")) return false
        val da = normalizeDigits(ka)
        val db = normalizeDigits(kb)
        val tailLen = minOf(10, minOf(da.length, db.length))
        return tailLen >= 7 && da.takeLast(tailLen) == db.takeLast(tailLen)
    }

    private fun uniqueRecipient(context: Context, query: String): ContactMatch? {
        val rawMatches = findContacts(context, query, limit = 20)
            .sortedByDescending { it.number.trim().startsWith("+") || it.number.trim().startsWith("00") }
        val matches = ArrayList<ContactMatch>(rawMatches.size)
        for (m in rawMatches) {
            if (matches.none { numbersMatch(it.number, m.number) }) {
                matches.add(m)
            }
        }
        val cleanQuery = stripDisplayDecorations(query).lowercase(Locale.US)
        return matches.singleOrNull { it.matchedBy.startsWith("saved_alias:") }
            ?: matches.singleOrNull { stripDisplayDecorations(it.name).lowercase(Locale.US) == cleanQuery }
            ?: matches.singleOrNull()
    }

    fun sendSms(context: Context, numberOrQuery: String, message: String, confirmed: Boolean): SmsActionResult {
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty()) {
            return SmsActionResult(false, false, false, numberOrQuery, "", "", "Please include the message text to send.")
        }

        val resolved = uniqueRecipient(context, numberOrQuery) ?: return SmsActionResult(false, false, false, "", cleanMsg, "", "Give me one exact contact or number.")
        val phoneNumber = resolved.number
        val label = resolved.name

        val directSmsAllowed = AutomationSettings.isEnabled(context, AutomationFeature.DIRECT_CALLS_SMS) &&
            PermissionChecker.hasPermission(context, Manifest.permission.SEND_SMS)

        if (!confirmed) {
            val action = if (directSmsAllowed) "Send SMS" else "Open SMS draft"
            return SmsActionResult(true, true, false, phoneNumber, cleanMsg,
                "$action for $label ($phoneNumber)?", "Check the recipient and message on your phone.")
        }
        if (!directSmsAllowed) {
            val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phoneNumber)}")).apply {
                putExtra("sms_body", cleanMsg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching { context.startActivity(smsIntent); true }.getOrDefault(false)
            val note = when {
                !AutomationSettings.isBuildSupported() -> "Play-safe draft ready — tap Send."
                !AutomationSettings.isEnabled(context, AutomationFeature.DIRECT_CALLS_SMS) -> "Direct SMS toggle is off — tap Send in Messages."
                else -> "tap Send to deliver."
            }
            return SmsActionResult(
                ok = opened,
                needsConfirmation = false,
                sent = false,
                phoneNumber = phoneNumber,
                message = cleanMsg,
                prompt = "",
                detail = if (opened) "Opened Messages with your text ready — $note" else "Couldn't open Messages."
            )
        }

        val sentOk = runCatching {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(cleanMsg)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(phoneNumber, null, cleanMsg, null, null)
            }
            true
        }.getOrDefault(false)

        return SmsActionResult(
            ok = sentOk,
            needsConfirmation = false,
            sent = sentOk,
            phoneNumber = phoneNumber,
            message = cleanMsg,
            prompt = "",
            detail = if (sentOk) "Sent your SMS to $label." else "Couldn't send the SMS right now."
        )
    }

    private fun queryContactsContract(
        context: Context,
        terms: List<String>,
        limit: Int,
        seenNumbers: MutableSet<String>,
        out: MutableList<ContactMatch>,
        sourceTag: String
    ) {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val lowerTerms = terms.map { it.lowercase(Locale.US) }

                val scored = ArrayList<Pair<Int, ContactMatch>>()
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    if (name.isEmpty() || num.isEmpty()) continue
                    val normNum = normalizeDigits(num)
                    if (normNum.length < 4 || normNum in seenNumbers) continue

                    val lowerName = stripDisplayDecorations(name).lowercase(Locale.US)
                    var bestScore = 0
                    for (term in lowerTerms) {
                        val s = when {
                            lowerName == term -> 100
                            lowerName.startsWith(term) -> 80
                            lowerName.contains(term) -> 60
                            term.length >= 3 && CrossScriptMatcher.scoreCrossScriptMatch(term, lowerName) >= .8f -> 55
                            else -> 0
                        }
                        if (s > bestScore) bestScore = s
                    }
                    if (bestScore > 0) {
                        scored.add(bestScore to ContactMatch(name, num, normNum, sourceTag))
                    }
                }
                scored.sortedWith(
                    compareByDescending<Pair<Int, ContactMatch>> { it.first }
                        .thenByDescending { it.second.number.trim().startsWith("+") || it.second.number.trim().startsWith("00") }
                ).forEach { (_, match) ->
                    val dedupKey = canonicalPhoneDedupKey(match.number)
                    val dup = out.any { numbersMatch(it.number, match.number) }
                    if (out.size < limit && !dup && seenNumbers.add(dedupKey)) {
                        out.add(match)
                    }
                }
            }
        }
    }

    private fun resolveInstalledWhatsAppPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            if (pm.getLaunchIntentForPackage(pkg) != null) return pkg
        }
        return null
    }

    private fun normalizeDigits(raw: String): String =
        raw.filter { it.isDigit() }

    /** Complete ITU-T E.164 ISO 3166-1 alpha-2 -> country calling code map (no regional bias). */
    private val ISO_TO_DIAL_CODE: Map<String, String> = mapOf(
        "AF" to "93", "AL" to "355", "DZ" to "213", "AS" to "1", "AD" to "376", "AO" to "244",
        "AI" to "1", "AG" to "1", "AR" to "54", "AM" to "374", "AW" to "297", "AU" to "61",
        "AT" to "43", "AZ" to "994", "BS" to "1", "BH" to "973", "BD" to "880", "BB" to "1",
        "BY" to "375", "BE" to "32", "BZ" to "501", "BJ" to "229", "BM" to "1", "BT" to "975",
        "BO" to "591", "BA" to "387", "BW" to "267", "BR" to "55", "VG" to "1", "BN" to "673",
        "BG" to "359", "BF" to "226", "BI" to "257", "KH" to "855", "CM" to "237", "CA" to "1",
        "CV" to "238", "KY" to "1", "CF" to "236", "TD" to "235", "CL" to "56", "CN" to "86",
        "CO" to "57", "KM" to "269", "CG" to "242", "CD" to "243", "CK" to "682", "CR" to "506",
        "CI" to "225", "HR" to "385", "CU" to "53", "CW" to "599", "CY" to "357", "CZ" to "420",
        "DK" to "45", "DJ" to "253", "DM" to "1", "DO" to "1", "EC" to "593", "EG" to "20",
        "SV" to "503", "GQ" to "240", "ER" to "291", "EE" to "372", "SZ" to "268", "ET" to "251",
        "FK" to "500", "FO" to "298", "FJ" to "679", "FI" to "358", "FR" to "33", "GF" to "594",
        "PF" to "689", "GA" to "241", "GM" to "220", "GE" to "995", "DE" to "49", "GH" to "233",
        "GI" to "350", "GR" to "30", "GL" to "299", "GD" to "1", "GP" to "590", "GU" to "1",
        "GT" to "502", "GG" to "44", "GN" to "224", "GW" to "245", "GY" to "592", "HT" to "509",
        "HN" to "504", "HK" to "852", "HU" to "36", "IS" to "354", "IN" to "91", "ID" to "62",
        "IR" to "98", "IQ" to "964", "IE" to "353", "IM" to "44", "IL" to "972", "IT" to "39",
        "JM" to "1", "JP" to "81", "JE" to "44", "JO" to "962", "KZ" to "7", "KE" to "254",
        "KI" to "686", "KP" to "850", "KR" to "82", "KW" to "965", "KG" to "996", "LA" to "856",
        "LV" to "371", "LB" to "961", "LS" to "266", "LR" to "231", "LY" to "218", "LI" to "423",
        "LT" to "370", "LU" to "352", "MO" to "853", "MG" to "261", "MW" to "265", "MY" to "60",
        "MV" to "960", "ML" to "223", "MT" to "356", "MH" to "692", "MQ" to "596", "MR" to "222",
        "MU" to "230", "YT" to "262", "MX" to "52", "FM" to "691", "MD" to "373", "MC" to "377",
        "MN" to "976", "ME" to "382", "MS" to "1", "MA" to "212", "MZ" to "258", "MM" to "95",
        "NA" to "264", "NR" to "674", "NP" to "977", "NL" to "31", "NC" to "687", "NZ" to "64",
        "NI" to "505", "NE" to "227", "NG" to "234", "NU" to "683", "NF" to "672", "MK" to "389",
        "MP" to "1", "NO" to "47", "OM" to "968", "PK" to "92", "PW" to "680", "PS" to "970",
        "PA" to "507", "PG" to "675", "PY" to "595", "PE" to "51", "PH" to "63", "PL" to "48",
        "PT" to "351", "PR" to "1", "QA" to "974", "RE" to "262", "RO" to "40", "RU" to "7",
        "RW" to "250", "KN" to "1", "LC" to "1", "VC" to "1", "WS" to "685", "SM" to "378",
        "ST" to "239", "SA" to "966", "SN" to "221", "RS" to "381", "SC" to "248", "SL" to "232",
        "SG" to "65", "SX" to "1", "SK" to "421", "SI" to "386", "SB" to "677", "SO" to "252",
        "ZA" to "27", "SS" to "211", "ES" to "34", "LK" to "94", "SD" to "249", "SR" to "597",
        "SE" to "46", "CH" to "41", "SY" to "963", "TW" to "886", "TJ" to "992", "TZ" to "255",
        "TH" to "66", "TL" to "670", "TG" to "228", "TK" to "690", "TO" to "676", "TT" to "1",
        "TN" to "216", "TR" to "90", "TM" to "993", "TC" to "1", "TV" to "688", "UG" to "256",
        "UA" to "380", "AE" to "971", "GB" to "44", "US" to "1", "UY" to "598", "UZ" to "998",
        "VU" to "678", "VA" to "39", "VE" to "58", "VN" to "84", "VI" to "1", "WF" to "681",
        "YE" to "967", "ZM" to "260", "ZW" to "263"
    )
    private val KNOWN_DIAL_CODES_DESC: List<String> =
        ISO_TO_DIAL_CODE.values.distinct().sortedByDescending { it.length }

    internal fun dialCodeForIso(iso: String): String? =
        ISO_TO_DIAL_CODE[iso.trim().uppercase(Locale.US)]

    internal fun resolveDefaultCountryDialCode(context: Context? = null): String? {
        val iso = runCatching {
            val tm = context?.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            tm?.networkCountryIso?.takeIf { it.length == 2 }
                ?: tm?.simCountryIso?.takeIf { it.length == 2 }
        }.getOrNull()?.uppercase(Locale.US) ?: Locale.getDefault().country.uppercase(Locale.US)
        return dialCodeForIso(iso)
    }

    internal fun normalizeToE164(
        rawNumber: String,
        defaultRegionIso: String = "",
        context: Context? = null
    ): String? {
        val cleanRaw = rawNumber.trim()
        val digits = normalizeDigits(cleanRaw)
        if (digits.length < 7) return null
        val region = defaultRegionIso.trim().uppercase(Locale.US).takeIf { it.length == 2 }
            ?: runCatching {
                val tm = context?.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                tm?.networkCountryIso?.takeIf { it.length == 2 }
                    ?: tm?.simCountryIso?.takeIf { it.length == 2 }
            }.getOrNull()?.uppercase(Locale.US)
            ?: Locale.getDefault().country.takeIf { it.length == 2 }?.uppercase(Locale.US)
            ?: ""

        // 1. Explicit international prefixes (any country worldwide)
        if (cleanRaw.startsWith("+") && digits.length in 7..15) return "+$digits"
        if (cleanRaw.startsWith("00") && digits.length in 9..17) {
            val intl = digits.removePrefix("00")
            if (intl.length in 7..15) return "+$intl"
        }
        // NANP international exit prefix (US/CA/etc.)
        if (region in setOf("US", "CA") && cleanRaw.startsWith("011") && digits.length in 10..18) {
            val intl = digits.removePrefix("011")
            if (intl.length in 7..15) return "+$intl"
        }

        // 2. Android framework E.164 formatter (handles trunk 0s & national lengths worldwide)
        if (region.isNotBlank()) {
            val fw = runCatching {
                android.telephony.PhoneNumberUtils.formatNumberToE164(cleanRaw, region)
            }.getOrNull()
            if (!fw.isNullOrBlank() && fw.startsWith("+") && fw.length in 8..16) return fw
        }

        // 3. Bare international number already containing a valid ITU-T country code (>=11 digits)
        if (digits.length in 11..15) {
            if (digits.startsWith("1") && digits.length == 11 && region in setOf("US", "CA")) {
                return "+$digits"
            }
            if (!cleanRaw.startsWith("0") && KNOWN_DIAL_CODES_DESC.any { digits.startsWith(it) && digits.length >= it.length + 7 }) {
                return "+$digits"
            }
        }

        // 4. Region-based fallback without guessing another country when region is unknown
        val dialCode = if (region.isNotBlank()) dialCodeForIso(region) else resolveDefaultCountryDialCode(context)
        if (dialCode.isNullOrBlank()) return null
        val national = digits.trimStart('0')
        val candidate = if (national.startsWith(dialCode) && national.length in (dialCode.length + 7)..15) {
            national
        } else if (national.length in 7..11) {
            "$dialCode$national"
        } else {
            return null
        }
        return candidate.takeIf { it.length in 7..15 }?.let { "+$it" }
    }

    private fun loadAliasMap(context: Context): Map<String, ContactAliasEntry> {
        val sp = context.applicationContext.getSharedPreferences(PREFS_ALIASES, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_ALIAS_MAP, null) ?: return emptyMap()
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val map = LinkedHashMap<String, ContactAliasEntry>()
            for ((k, v) in root) {
                val obj = v as? JsonObject ?: continue
                map[k] = ContactAliasEntry(
                    alias = k,
                    contactName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    phoneNumber = obj["phone"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun persistAliasMap(context: Context, map: Map<String, ContactAliasEntry>) {
        val encoded = buildJsonObject {
            for ((k, entry) in map) {
                put(
                    k,
                    buildJsonObject {
                        put("name", entry.contactName)
                        put("phone", entry.phoneNumber)
                    }
                )
            }
        }
        context.applicationContext
            .getSharedPreferences(PREFS_ALIASES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ALIAS_MAP, json.encodeToString(encoded))
            .apply()
    }
}
