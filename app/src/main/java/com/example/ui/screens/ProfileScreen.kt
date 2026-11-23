package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.auth.MobAuthState
import com.example.model.UserPreferences
import com.example.ui.components.CircleIconBadge
import com.example.ui.components.CircleTextBadge
import com.example.ui.components.GroupedCardContainer
import com.example.ui.components.MobLogo
import com.example.ui.components.SettingsFullDivider
import com.example.ui.components.SettingsInsetDivider
import com.example.ui.components.SettingsRowItem
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBadgeBlue
import com.example.ui.theme.MobBadgeGray
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun ProfileScreen(
    preferences: UserPreferences,
    authState: MobAuthState,
    highContrastBorders: Boolean,
    onOpenMobAccount: () -> Unit,
    onOpenEditProfile: () -> Unit,
    onOpenGoogleAccount: () -> Unit,
    onOpenAccountPrivacy: () -> Unit,
    onOpenSettings: () -> Unit,
    onBackToHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBackToHome)

    val accountSubtitle = if (authState.isSignedIn) {
        authState.email?.takeIf { it.isNotBlank() }
            ?: authState.user?.displayName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.settings_account_signed_in_label)
    } else {
        stringResource(R.string.mob_account_subtitle)
    }

    val googleTrailing = if (authState.isSignedIn) {
        authState.email?.takeIf { it.isNotBlank() }?.substringBefore("@")
            ?: stringResource(R.string.settings_account_signed_in_label)
    } else {
        null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .testTag("profile_screen_container")
        ) {
            Text(
                text = stringResource(R.string.profile_title),
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 30.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MobTextPrimary,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("profile_heading_title")
            )

            Spacer(modifier = Modifier.height(20.dp))

            // MOB Account & Edit Profile grouped card matching Profile.png
            GroupedCardContainer(
                highContrastBorders = highContrastBorders,
                cornerRadius = 20.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onOpenMobAccount)
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                        .testTag("profile_mob_account_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MobLogo(height = 46.dp)
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.mob_account_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = MobTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = accountSubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MobTextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }

                SettingsFullDivider()

                SettingsRowItem(
                    title = stringResource(R.string.edit_profile_title),
                    trailingValue = preferences.userName.takeIf { it.isNotBlank() },
                    onClick = onOpenEditProfile,
                    modifier = Modifier.testTag("profile_edit_profile_row")
                )
            }

            Spacer(modifier = Modifier.height(26.dp))

            Text(
                text = stringResource(R.string.section_account),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextSecondary,
                modifier = Modifier
                    .padding(start = 6.dp, bottom = 10.dp)
                    .semantics { heading() }
            )

            GroupedCardContainer(
                highContrastBorders = highContrastBorders,
                cornerRadius = 20.dp
            ) {
                SettingsRowItem(
                    title = stringResource(R.string.google_account_title),
                    trailingValue = googleTrailing,
                    leadingBadge = {
                        CircleTextBadge(
                            backgroundColor = MobBadgeBlue,
                            letter = "G",
                            size = 34.dp
                        )
                    },
                    onClick = onOpenGoogleAccount,
                    modifier = Modifier.testTag("profile_google_account_row")
                )

                SettingsInsetDivider(startPadding = 64.dp)

                SettingsRowItem(
                    title = stringResource(R.string.account_privacy_title),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgeGray,
                            icon = Icons.Outlined.PersonOutline,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    },
                    onClick = onOpenAccountPrivacy,
                    modifier = Modifier.testTag("profile_account_privacy_row")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            GroupedCardContainer(
                highContrastBorders = highContrastBorders,
                cornerRadius = 20.dp
            ) {
                SettingsRowItem(
                    title = stringResource(R.string.settings_title),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgeGray,
                            icon = Icons.Outlined.Settings,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    },
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("profile_settings_row")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
