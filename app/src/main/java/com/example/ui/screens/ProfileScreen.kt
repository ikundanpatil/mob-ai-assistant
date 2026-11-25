package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
import com.example.ui.components.SettingsInsetDivider
import com.example.ui.components.SettingsRowItem
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBadgeBlueBg
import com.example.ui.theme.MobBadgeBlueFg
import com.example.ui.theme.MobBadgePurpleBg
import com.example.ui.theme.MobBadgePurpleFg
import com.example.ui.theme.MobBadgeTealBg
import com.example.ui.theme.MobBadgeTealFg
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedControl
import com.example.ui.theme.MobProfileGlowTop
import com.example.ui.theme.MobSurface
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

    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val borderColor = if (highContrastBorders) MobBorderStrong else MobDivider

    val accountTitle = if (authState.isSignedIn) {
        authState.user?.displayName?.takeIf { it.isNotBlank() }
            ?: preferences.userName.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.mob_account_title)
    } else {
        preferences.userName.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.mob_account_title)
    }

    val accountSubtitle = if (authState.isSignedIn) {
        authState.email?.takeIf { it.isNotBlank() }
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

    val heroShape = RoundedCornerShape(24.dp)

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
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 28.dp)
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

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.profile_subtitle),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                color = MobTextSecondary
            )

            Spacer(modifier = Modifier.height(20.dp))

            // MOB Account hero card with top-left subtle violet glow + Edit Profile pill matching Profile.png
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(heroShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(MobProfileGlowTop, MobSurface),
                            center = Offset(120f, 80f),
                            radius = 640f
                        )
                    )
                    .border(borderWidth, borderColor, heroShape)
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClick = onOpenMobAccount)
                        .testTag("profile_mob_account_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MobLogo(height = 56.dp)
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = accountTitle,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = accountSubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Button(
                    onClick = onOpenEditProfile,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobElevatedControl,
                        contentColor = MobTextPrimary
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp, horizontal = 18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("profile_edit_profile_row")
                ) {
                    Text(
                        text = stringResource(R.string.edit_profile_title),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            Text(
                text = stringResource(R.string.profile_section_your_account),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobTextPrimary,
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 12.dp)
                    .semantics { heading() }
            )

            GroupedCardContainer(
                highContrastBorders = highContrastBorders,
                cornerRadius = 22.dp
            ) {
                SettingsRowItem(
                    title = stringResource(R.string.google_account_title),
                    trailingValue = googleTrailing,
                    leadingBadge = {
                        CircleTextBadge(
                            backgroundColor = MobBadgeBlueBg,
                            letter = "G",
                            size = 36.dp,
                            textTint = MobBadgeBlueFg
                        )
                    },
                    onClick = onOpenGoogleAccount,
                    modifier = Modifier.testTag("profile_google_account_row")
                )

                SettingsInsetDivider(startPadding = 66.dp)

                SettingsRowItem(
                    title = stringResource(R.string.account_privacy_title),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgeTealBg,
                            icon = Icons.Outlined.VerifiedUser,
                            size = 36.dp,
                            iconSize = 18.dp,
                            iconTint = MobBadgeTealFg
                        )
                    },
                    onClick = onOpenAccountPrivacy,
                    modifier = Modifier.testTag("profile_account_privacy_row")
                )

                SettingsInsetDivider(startPadding = 66.dp)

                SettingsRowItem(
                    title = stringResource(R.string.settings_title),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgePurpleBg,
                            icon = Icons.Outlined.Settings,
                            size = 36.dp,
                            iconSize = 18.dp,
                            iconTint = MobBadgePurpleFg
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
