package com.example.services

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import com.example.model.DeviceAction
import com.example.model.DeviceActionType

object DeviceActionExecutor {

    private const val TAG = "DeviceActionExecutor"
    fun validateAndSanitize(action: DeviceAction): DeviceAction? {
        if (action.type == DeviceActionType.NONE) return null
        val sanitizedLabel = action.label.replace(Regex("[\\p{Cntrl}]"), "").trim().take(40)
        if (sanitizedLabel.isEmpty()) return null
        val rawPayload = action.payload.replace(Regex("[\\p{Cntrl}]"), "").trim()

        val validPayload = when (action.type) {
            DeviceActionType.NONE -> return null
            DeviceActionType.DIAL_PHONE -> {
                when (val parsed = PhoneNumberParser.parse(rawPayload)) {
                    is PhoneParseResult.ValidNumber -> parsed.normalizedNumber
                    is PhoneParseResult.ContactName -> parsed.displayName
                    is PhoneParseResult.AmbiguousOrInvalid -> return null
                }
            }
            DeviceActionType.SET_ALARM -> {
                val parts = rawPayload.split("|", limit = 2)
                val timeParts = parts.firstOrNull()?.split(":")
                val hour = timeParts?.getOrNull(0)?.trim()?.toIntOrNull()?.takeIf { it in 0..23 }
                    ?: return null
                val minute = timeParts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it in 0..59 }
                    ?: return null
                val label = parts.getOrNull(1)?.trim().orEmpty().take(60).ifBlank { "MOB Reminder" }
                "%02d:%02d|%s".format(hour, minute, label)
            }
            DeviceActionType.CREATE_REMINDER -> {
                rawPayload.take(80).ifBlank { return null }
            }
            DeviceActionType.OPEN_MAPS -> {
                rawPayload.take(100).ifBlank { return null }
            }
        }

        return action.copy(
            label = sanitizedLabel,
            payload = validPayload
        )
    }

    fun execute(context: Context, action: DeviceAction): Boolean {
        val validated = validateAndSanitize(action) ?: return false
        return try {
            val intent = when (validated.type) {
                DeviceActionType.NONE -> return false
                DeviceActionType.DIAL_PHONE -> {
                    when (val parsed = PhoneNumberParser.parse(validated.payload)) {
                        is PhoneParseResult.ValidNumber ->
                            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${parsed.normalizedNumber}"))
                        is PhoneParseResult.ContactName ->
                            Intent(Intent.ACTION_DIAL)
                        is PhoneParseResult.AmbiguousOrInvalid -> return false
                    }
                }
                DeviceActionType.SET_ALARM -> {
                    val parts = validated.payload.split("|", limit = 2)
                    val timeParts = parts.firstOrNull()?.split(":")
                    val hour = timeParts?.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 20
                    val minute = timeParts?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                    val label = parts.getOrNull(1).orEmpty().ifBlank { "MOB Reminder" }
                    Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                }
                DeviceActionType.CREATE_REMINDER -> {
                    Intent(Intent.ACTION_INSERT).apply {
                        data = CalendarContract.Events.CONTENT_URI
                        putExtra(CalendarContract.Events.TITLE, validated.payload)
                    }
                }
                DeviceActionType.OPEN_MAPS -> {
                    val encoded = Uri.encode(validated.payload)
                    Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
                }
            }

            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else {
                Log.w(TAG, "No activity found to handle ${validated.type}")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute device action ${validated.type}", e)
            false
        }
    }
}
