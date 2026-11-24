package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.MobDestination
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBottomBarSurface
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun MobBottomNavigationBar(
    currentDestination: MobDestination,
    onSelectDestination: (MobDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val dockShape = RoundedCornerShape(32.dp)
    val pillShape = RoundedCornerShape(24.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MobBackgroundBlack)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .clip(dockShape)
                .background(MobBottomBarSurface)
                .border(1.dp, MobDivider, dockShape)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MobDestination.bottomTabs.forEach { destination ->
                val selected = destination == currentDestination
                val icon = destinationIcon(destination, selected)
                val labelText = stringResource(destination.labelRes)
                val contentTint = if (selected) MobAccentLavender else MobTextSecondary

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 54.dp)
                        .clip(pillShape)
                        .background(if (selected) MobNavIndicator else Color.Transparent)
                        .clickable { onSelectDestination(destination) }
                        .padding(horizontal = 8.dp, vertical = 7.dp)
                        .testTag("nav_tab_${destination.route}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = labelText,
                        tint = contentTint,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = labelText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                        ),
                        color = contentTint,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun MobSideNavigationRail(
    currentDestination: MobDestination,
    onSelectDestination: (MobDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier.background(MobBackgroundBlack)) {
        NavigationRail(
            containerColor = MobBottomBarSurface,
            contentColor = MobTextPrimary,
            windowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Vertical + WindowInsetsSides.Start
            ),
            modifier = Modifier
                .fillMaxHeight()
                .testTag("mob_side_navigation_rail")
        ) {
            MobDestination.bottomTabs.forEach { destination ->
                val selected = destination == currentDestination
                val labelText = stringResource(destination.labelRes)
                NavigationRailItem(
                    selected = selected,
                    onClick = { onSelectDestination(destination) },
                    icon = {
                        Icon(
                            imageVector = destinationIcon(destination, selected),
                            contentDescription = labelText,
                            modifier = Modifier.size(22.dp)
                        )
                    },
                    label = {
                        Text(
                            text = labelText,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = MobAccentLavender,
                        selectedTextColor = MobAccentLavender,
                        indicatorColor = MobNavIndicator,
                        unselectedIconColor = MobTextSecondary,
                        unselectedTextColor = MobTextSecondary
                    ),
                    modifier = Modifier.testTag("nav_rail_${destination.route}")
                )
            }
        }
        VerticalDivider(
            thickness = 1.dp,
            color = MobDivider,
            modifier = Modifier.fillMaxHeight()
        )
    }
}

private fun destinationIcon(destination: MobDestination, selected: Boolean) = when (destination) {
    MobDestination.HOME -> if (selected) Icons.Filled.Home else Icons.Outlined.Home
    MobDestination.CONVERSATION -> if (selected) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline
    MobDestination.PROFILE -> if (selected) Icons.Filled.Person else Icons.Outlined.PersonOutline
    MobDestination.HISTORY -> if (selected) Icons.Filled.History else Icons.Outlined.History
}
