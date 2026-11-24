package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedControl
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobErrorContainer
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSuccess
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import java.text.DateFormat
import java.util.Date
import java.util.Locale

enum class SettingsSubPage {
    MOB_ACCOUNT,
    EDIT_PROFILE,
    GOOGLE_ACCOUNT,
    ACCOUNT_PRIVACY,
    NOTIFICATIONS,
    PERMISSIONS,
    APPEARANCE,
    VOICE_SPEECH,
    PERSONAL_VOICE,
    ASSISTANT_PREFERENCES,
    HELP_SUPPORT,
    PRIVACY_POLICY,
    ABOUT_MOB
}

@Composable
fun CircleIconBadge(
    backgroundColor: Color,
    icon: ImageVector,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    iconTint: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun CircleTextBadge(
    backgroundColor: Color,
    letter: String,
    size: Dp = 36.dp,
    textTint: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            ),
            color = textTint
        )
    }
}

@Composable
fun GroupedCardContainer(
    highContrastBorders: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val borderColor = if (highContrastBorders) MobBorderStrong else MobDivider
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MobSurface)
            .border(borderWidth, borderColor, shape),
        content = content
    )
}

@Composable
fun SettingsRowItem(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingBadge: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    trailingValue: String? = null,
    showChevron: Boolean = true,
    titleColor: Color = MobTextPrimary
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingBadge != null) {
            leadingBadge()
            Spacer(modifier = Modifier.width(14.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MobTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (!trailingValue.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = trailingValue,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary,
                maxLines = 1
            )
        }

        if (showChevron) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MobTextMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun SettingsInsetDivider(startPadding: Dp = 66.dp) {
    HorizontalDivider(
        thickness = 1.dp,
        color = MobDivider,
        modifier = Modifier.padding(start = startPadding, end = 16.dp)
    )
}

@Composable
fun SettingsFullDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MobDivider
    )
}

@Composable
fun SettingsSubPageScaffold(
    title: String,
    backContentDescription: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backTestTag: String = "settings_subpage_back_button",
    scrollTestTag: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack)
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag(backTestTag)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = backContentDescription,
                        tint = MobTextPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                    color = MobTextPrimary,
                    modifier = Modifier.semantics { heading() }
                )
            }

            val scrollModifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .let { base ->
                    if (scrollTestTag != null) base.testTag(scrollTestTag) else base
                }

            Column(
                modifier = scrollModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content
            )
        }
    }
}

@Composable
fun SettingsSectionCard(
    title: String,
    icon: ImageVector,
    borderWidth: Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MobSurface)
            .border(borderWidth, MobDivider, shape)
            .padding(18.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(bottom = 14.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MobAccentLavender,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MobTextPrimary,
                modifier = Modifier.semantics { heading() }
            )
        }
        content()
    }
}

@Composable
fun SettingsDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MobDivider,
        modifier = Modifier.padding(vertical = 14.dp)
    )
}

@Composable
fun SettingsOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    borderWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(if (selected) MobNavIndicator else MobElevatedSurface)
            .border(
                width = borderWidth,
                color = if (selected) MobAccentLavender else MobDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
        MobRadioDot(selected = selected)
    }
}

@Composable
fun MobRadioDot(
    selected: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(
                width = 1.5.dp,
                color = if (selected) MobAccentLavender else MobTextSecondary,
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MobAccentLavender)
            )
        }
    }
}

@Composable
fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MobInkOnAccent,
                checkedTrackColor = MobAccentLavender,
                uncheckedThumbColor = MobTextSecondary,
                uncheckedTrackColor = MobElevatedControl,
                uncheckedBorderColor = MobDivider
            )
        )
    }
}

@Composable
fun SettingsPillChoice(
    label: String,
    selected: Boolean,
    borderWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) MobAccentLavender else MobElevatedSurface)
            .border(
                width = borderWidth,
                color = if (selected) MobAccentLavender else MobDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MobInkOnAccent else MobTextPrimary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun BackupInlineStatusCard(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit
) {
    val bg = if (isError) MobErrorContainer else MobElevatedSurface
    val border = if (isError) MobError.copy(alpha = 0.65f) else MobSuccess.copy(alpha = 0.55f)
    val textColor = if (isError) MobError else MobSuccess
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onDismiss) {
            Text(
                text = stringResource(R.string.dismiss_action),
                style = MaterialTheme.typography.labelLarge,
                color = textColor
            )
        }
    }
}

@Composable
fun PermissionStatusRow(
    title: String,
    granted: Boolean,
    actionLabel: String,
    borderWidth: Dp,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (granted) {
                    stringResource(R.string.settings_perm_granted)
                } else {
                    stringResource(R.string.settings_perm_not_granted)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (granted) MobSuccess else MobWarning
            )
        }
        androidx.compose.material3.OutlinedButton(
            onClick = onAction,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(borderWidth, MobDivider),
            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
            modifier = Modifier.minimumInteractiveComponentSize()
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
fun ColorSwatchDot(
    fill: Color,
    border: Color
) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, border, CircleShape)
    )
}

@Composable
fun settingsTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MobTextPrimary,
    unfocusedTextColor = MobTextPrimary,
    focusedContainerColor = MobElevatedSurface,
    unfocusedContainerColor = MobElevatedSurface,
    focusedBorderColor = MobAccentLavender,
    unfocusedBorderColor = MobDivider,
    cursorColor = MobAccentLavender
)

fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / kb)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f MB", bytes / mb)
        else -> String.format(Locale.getDefault(), "%.2f GB", bytes / gb)
    }
}

fun formatTimestampReadable(timestampMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestampMs))

fun hasAppPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        hasAppPermission(context, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        true
    }
}

fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}
