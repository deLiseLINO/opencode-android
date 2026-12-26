package ai.opencode.feature.drawer.switcher

import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.HomeConnectionFeature
import ai.opencode.feature.drawer.HomeFeature
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.ServerMenuStatus
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.friendlyName
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The server a new session starts on, beside its draft's projects. */
@Composable
internal fun DraftServerPicker(store: StoreOf<HomeFeature.State, HomeFeature.Action>, servers: List<OpenCodeServer>) {
    val current by store.observe { it.server }
    val status by store.observe { it.connection.displayedStatus }
    val switchingTo by store.observe { it.switchingTo }
    val credentialsRejected by store.observe { it.credentialsRejected }
    val reachability by store.observe { it.serverReachability }
    val shown = switchingTo ?: current
    val presentation = DrawerTitle.Presentation(
        serverCount = servers.size,
        status = if (switchingTo == null) status else HomeConnectionFeature.State.ConnectionStatus.connected,
        credentialsRejected = credentialsRejected,
    )
    val state = if (switchingTo == null) presentation.accessibilityValue else stringResource(R.string.drawer_server_connecting_state)
    val colors = OpenCodeTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.DropdownList, onClickLabel = presentation.accessibilityHint) { expanded = true }
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp)
                .clearAndSetSemantics {
                    contentDescription = shown.friendlyName
                    stateDescription = state
                    testTag = "draft-server"
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                shown.friendlyName,
                modifier = Modifier.widthIn(max = 160.dp),
                style = OpenCodeTextStyles.subheadline.copy(fontWeight = FontWeight.Medium),
                color = if (presentation.isDimmed) colors.secondaryText else colors.text,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            OpenCodeIcon(SFSymbol.ChevronDown, contentDescription = null, size = 18.dp, tint = colors.secondaryText)
        }
        ServerMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            shown = shown,
            servers = servers,
            presentation = presentation,
            menuStatus = { ServerMenuStatus.of(it, current, status, credentialsRejected, switchingTo, reachability) },
            onSwitch = { store.send(HomeFeature.Action.Delegate(HomeFeature.DelegateAction.DraftServerTapped(it))) },
            onRetry = { store.send(HomeFeature.Action.RetryConnectionTapped) },
            onEdit = { store.send(HomeFeature.Action.Delegate(HomeFeature.DelegateAction.EditServerRequested(current))) },
            onManage = null,
        )
    }
}
