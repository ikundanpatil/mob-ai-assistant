package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.MobDestination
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
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MobBottomBarSurface)
    ) {
        HorizontalDivider(thickness = 0.8.dp, color = MobDivider)
        NavigationBar(
            containerColor = MobBottomBarSurface,
            contentColor = MobTextPrimary,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets.navigationBars
        ) {
            MobDestination.bottomTabs.forEach { destination ->
                val selected = destination == currentDestination
                val icon = destinationIcon(destination, selected)
                val labelText = stringResource(destination.labelRes)
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelectDestination(destination) },
                    icon = {
                        Icon(
                            imageVector = icon,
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
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MobTextPrimary,
                        selectedTextColor = MobTextPrimary,
                        indicatorColor = MobNavIndicator,
                        unselectedIconColor = MobTextSecondary,
                        unselectedTextColor = MobTextSecondary
                    ),
                    modifier = Modifier.testTag("nav_tab_${destination.route}")
                )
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
                        selectedIconColor = MobTextPrimary,
                        selectedTextColor = MobTextPrimary,
                        indicatorColor = MobNavIndicator,
                        unselectedIconColor = MobTextSecondary,
                        unselectedTextColor = MobTextSecondary
                    ),
                    modifier = Modifier.testTag("nav_rail_${destination.route}")
                )
            }
        }
        VerticalDivider(
            thickness = 0.8.dp,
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
