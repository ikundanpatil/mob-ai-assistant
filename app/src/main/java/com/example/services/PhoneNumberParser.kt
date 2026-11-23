package com.example.services

sealed interface PhoneParseResult {
    data class ValidNumber(val normalizedNumber: String) : PhoneParseResult
    data class ContactName(val displayName: String) : PhoneParseResult
    data class AmbiguousOrInvalid(val reason: String) : PhoneParseResult
}

/**
 * Validates and parses phone call targets without stripping names onto digits,
 * promoting extensions to standalone phone numbers, or mutating the user's intended digits.
 */
object PhoneNumberParser {

    private val EXTENSION_REGEX = Regex(
        """(?i)(?:\b(?:ext\.?|extension|ex)\b|[,;#]|(?<=\d)\s*x)\s*\d*"""
    )
    private val MULTI_NUMBER_SEPARATORS = Regex("""(?i)(?:\bor\b|\band\b|[/|])""")
    private val MULTIPLE_DIGIT_GROUPS_WITH_WORDS = Regex(""".*\p{L}+.*\d+.*|.*\d+.*\p{L}+.*""")
    private val VALID_CONTACT_NAME_CHARS = Regex("""^[\p{L}\s.'-]+$""")

    fun parse(rawInput: String): PhoneParseResult {
        val cleaned = rawInput.replace(Regex("[\\p{Cntrl}]"), "").trim()
        if (cleaned.isEmpty()) {
            return PhoneParseResult.AmbiguousOrInvalid("No contact name or phone number provided.")
        }

        // Reject standalone or appended extensions instead of dialing extension digits or silently dropping them.
        if (EXTENSION_REGEX.containsMatchIn(cleaned)) {
            return PhoneParseResult.AmbiguousOrInvalid(
                "This target includes an extension. Please clarify the main phone number without an extension."
            )
        }

        // Reject ambiguous multi-number payloads (e.g., "555-1234 or 555-5678").
        if (MULTI_NUMBER_SEPARATORS.containsMatchIn(cleaned)) {
            return PhoneParseResult.AmbiguousOrInvalid(
                "Multiple call targets detected. Please clarify which contact or number you want to dial."
            )
        }

        val hasDigits = cleaned.any { it.isDigit() }
        val hasLetters = cleaned.any { it.isLetter() }

        if (!hasDigits) {
            return if (hasLetters && VALID_CONTACT_NAME_CHARS.matches(cleaned)) {
                PhoneParseResult.ContactName(cleaned.take(60))
            } else {
                PhoneParseResult.AmbiguousOrInvalid("Could not understand the contact name.")
            }
        }

        // Never strip a person's name out of mixed text like "Rahul 101" and dial "101".
        if (hasLetters || MULTIPLE_DIGIT_GROUPS_WITH_WORDS.matches(cleaned)) {
            return PhoneParseResult.AmbiguousOrInvalid(
                "Mixed contact name and digits. Please clarify whether to open Contacts or provide the full phone number."
            )
        }

        // Only formatting characters allowed alongside digits and an optional leading '+'.
        val allowedChars = setOf(' ', '-', '(', ')', '.')
        var seenPlus = false
        val normalized = StringBuilder()
        var digitCount = 0

        for ((index, ch) in cleaned.withIndex()) {
            when {
                ch == '+' -> {
                    if (index != 0 || seenPlus) {
                        return PhoneParseResult.AmbiguousOrInvalid(
                            "Invalid '+' placement in phone number."
                        )
                    }
                    seenPlus = true
                    normalized.append(ch)
                }
                ch.isDigit() -> {
                    normalized.append(ch)
                    digitCount++
                }
                ch in allowedChars -> Unit
                else -> {
                    return PhoneParseResult.AmbiguousOrInvalid(
                        "Unsupported characters in phone number."
                    )
                }
            }
        }

        // Enforce realistic dialable phone length (E.164 max 15 digits; >= 7 digits for local/national numbers).
        if (digitCount < 7 || digitCount > 15) {
            return PhoneParseResult.AmbiguousOrInvalid(
                "Phone number must contain between 7 and 15 digits."
            )
        }

        val numberStr = normalized.toString()
        val digitsOnly = if (numberStr.startsWith("+")) numberStr.substring(1) else numberStr
        if (digitsOnly.all { it == '0' }) {
            return PhoneParseResult.AmbiguousOrInvalid("Phone number cannot be all zeros.")
        }

        // Reject international prefix with missing country/subscriber substance (e.g., "+0..." or "+1111111" wait allow real "+1..."!).
        if (seenPlus && digitsOnly.startsWith("0")) {
            return PhoneParseResult.AmbiguousOrInvalid("International phone numbers cannot start with +0.")
        }

        return PhoneParseResult.ValidNumber(numberStr)
    }
}
