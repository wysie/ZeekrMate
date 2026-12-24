package com.openzeekr.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import android.content.Intent
import android.net.Uri
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.ble.DkProvisioning
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.widget.WidgetVehicle
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.widget.WidgetSelection
import kotlinx.coroutines.launch

internal enum class Tab(@StringRes val labelRes: Int, val icon: ImageVector, val parent: Tab? = null) {
    VEHICLE(R.string.nav_tab_vehicle, Icons.Filled.DirectionsCar),
    PARKING(R.string.nav_tab_location, Icons.Filled.LocationOn),
    SECURITY(R.string.nav_tab_security, Icons.Filled.Shield),
    SCHEDULE(R.string.nav_tab_schedule, Icons.Filled.CalendarMonth),
    SETTINGS(R.string.nav_tab_settings, Icons.Filled.Settings),
    KEY(R.string.setup_digital_key, Icons.Filled.VpnKey, SECURITY),
    LOCATIONS(R.string.saved_locations, Icons.Filled.LocationOn, SECURITY),
    UPDATES(R.string.settings_vehicle_updates, Icons.Filled.SystemUpdate, SETTINGS),
    ANDROID_AUTO(R.string.nav_tab_android_auto, Icons.Filled.Cast, SETTINGS),
    // Sentry footage/live-view stays hidden (sentinel-monitoring-service is CN-only /
    // unrouted on EU). SentryScreen is kept in the tree for when a workaround is found.
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppRoot(
    deps: Deps,
    widgetFindCarSelection: String? = null,
    onFindCarRequestConsumed: () -> Unit = {},
    widgetSheet: com.openzeekr.app.WidgetSheetRequest? = null,
    consumeWidgetSheet: () -> Unit = {},
) {
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val snackbar: (String) -> Unit = { msg -> scope.launch { snackbarHost.showSnackbar(msg) } }

    // Flow (mirrors the stock app): logged out -> Settings/login; logged in but no
    // key yet -> the key is available under Security. Once provisioned, the foreground
    // key service runs to keep BLE connected.
    val cfg by deps.config.config.collectAsState()
    val prov by deps.provisioning.state.collectAsState()
    val loggedIn = cfg.accessToken.isNotBlank()
    val provisioned = remember(prov.step) { deps.dkIdentity.isProvisioned } ||
        prov.step == DkProvisioning.Step.DONE

    // First run: guided wizard (login → key). Skip straight to the app once done.
    if (!cfg.onboardingDone) {
        OnboardingScreen(deps, onDone = { deps.config.update { it.copy(onboardingDone = true) } })
        return
    }

    AppBootstrap(deps, serviceEnabled = loggedIn && provisioned)

    // Account taken over on another device (TSP 079021): the interceptor already cleared the
    // token (so we're now on the signed-out flow) - just explain why. Mirrors the stock app,
    // which also signs you out when the account goes active elsewhere.
    val loggedInElsewhere by com.openzeekr.app.net.SessionSignal.loggedInElsewhere.collectAsState()
    LaunchedEffect(loggedInElsewhere) {
        if (loggedInElsewhere) {
            snackbar(context.getString(R.string.nav_signed_out_elsewhere))
            com.openzeekr.app.net.SessionSignal.loggedInElsewhere.value = false
        }
    }
    // Token aged out (079012). The token is already cleared, so we're on the signed-out flow - explain why. (#22)
    val sessionExpired by com.openzeekr.app.net.SessionSignal.sessionExpired.collectAsState()
    LaunchedEffect(sessionExpired) {
        if (sessionExpired) {
            snackbar(context.getString(R.string.nav_session_expired))
            com.openzeekr.app.net.SessionSignal.sessionExpired.value = false
        }
    }

    val pushCtx = androidx.compose.ui.platform.LocalContext.current

    // New-version prompt. The Settings "update available" row is easy to miss, so surface a dialog when
    // a newer GitHub release than the installed build is found (deps.checkForUpdate runs at startup).
    // Persist the dismissed version so we prompt ONCE per new release, not on every launch - and prompt
    // again when an even newer one appears.
    val update by deps.updateAvailable.collectAsState()
    var updateDismissed by remember {
        mutableStateOf(runCatching {
            pushCtx.getSharedPreferences("oz_update", android.content.Context.MODE_PRIVATE)
                .getString("dismissed_version", "") ?: ""
        }.getOrDefault(""))
    }
    val dismissUpdate: (String) -> Unit = { v ->
        updateDismissed = v
        runCatching {
            pushCtx.getSharedPreferences("oz_update", android.content.Context.MODE_PRIVATE)
                .edit().putString("dismissed_version", v).apply()
        }
    }
    var showUpdateManually by rememberSaveable { mutableStateOf(false) }
    update?.let { rel ->
        if (showUpdateManually || rel.version != updateDismissed) {
            AppUpdateDialog(deps.appVersion, rel) {
                showUpdateManually = false
                dismissUpdate(rel.version)
            }
        }
    }

    val bleState by deps.ble.state.collectAsState()
    val bleReady = bleState == DkBleManager.State.SESSION_READY && deps.vehicleControl.bleConnectedTo(cfg.vin)
    val defaultCarName = stringResource(R.string.nav_default_car_name)
    val carName = cfg.carNickname.ifBlank { defaultCarName }
    var renaming by remember(cfg.vin, cfg.userId, loggedIn) { mutableStateOf(false) }
    var showCarMenu by remember { mutableStateOf(false) }   // multi-car switcher dropdown

    // Message center (charging done, abnormal parking, alarms, OTA, …) - a bell in the
    // top bar with an unread badge; opening it takes over the screen.
    var showInbox by remember { mutableStateOf(false) }
    val activeSelection = WidgetSelection.from(cfg)
    var securitySheet by remember(activeSelection) { mutableStateOf<com.openzeekr.app.WidgetSheetRequest?>(null) }
    val equipment by deps.capabilities.state.collectAsState()
    val findModes = WidgetVehicle.findCarModes(context, activeSelection, equipment.forVehicle(cfg.vin))
    LaunchedEffect(activeSelection) { if (activeSelection != null) deps.capabilities.ensureLoaded() }
    var findCarSelection by rememberSaveable { mutableStateOf<String?>(null) }
    var findingCar by remember { mutableStateOf(false) }
    LaunchedEffect(activeSelection?.key) {
        if (findCarSelection != activeSelection?.key) findCarSelection = null
    }
    LaunchedEffect(widgetFindCarSelection) {
        if (widgetFindCarSelection != null) {
            if (activeSelection?.key == widgetFindCarSelection && !findingCar) {
                showInbox = false
                findCarSelection = widgetFindCarSelection
            }
            onFindCarRequestConsumed()
        }
    }
    var unread by remember { mutableIntStateOf(0) }
    val refreshUnread: () -> Unit = {
        if (loggedIn) deps.appScope.launch {
            when (val r = deps.inbox.unreadCount()) {
                is com.openzeekr.app.remote.CallResult.Ok -> unread = r.value
                is com.openzeekr.app.remote.CallResult.Err -> {}
            }
            deps.refreshInvites()   // cheap piggyback: catch an invite that arrived after login
        }
    }
    LaunchedEffect(loggedIn) { refreshUnread() }

    // Car-share invitations addressed to us (a car someone shared) - surfaced as a dialog so the
    // user can accept/decline in-app instead of opening the stock app. Held in Deps as a shared flow
    // so both the auto-check here AND the manual "Check for shared cars" button in Settings drive the
    // same dialog. Re-checked on login, when the app returns to the foreground, and after acting on one.
    val invites by deps.pendingInvites.collectAsState()
    var inviteBusy by remember { mutableStateOf(false) }
    var acceptedInvite by remember(cfg.accountUuid, cfg.userId, loggedIn) {
        mutableStateOf<com.openzeekr.app.net.model.ShareInvite?>(null)
    }
    fun syncAccepted(invite: com.openzeekr.app.net.model.ShareInvite, account: com.openzeekr.app.config.SecretsConfig) {
        inviteBusy = true
        scope.launch {
            try {
                val result = deps.share.syncAcceptedCar(invite.vin, account)
                if (result is com.openzeekr.app.remote.CallResult.Ok && result.value) {
                    acceptedInvite = null
                    snackbar(context.getString(R.string.nav_car_added))
                    deps.vehicleState.refresh()
                    deps.capabilities.reload()
                } else {
                    acceptedInvite = invite
                    if (result is com.openzeekr.app.remote.CallResult.Err) snackbar(result.message)
                }
            } finally {
                inviteBusy = false
            }
        }
    }
    // Re-check on login and whenever the inbox unread is refreshed (which happens on the vehicle
    // screen and after closing the inbox), so an invite that arrives after login still surfaces.
    LaunchedEffect(loggedIn) { deps.refreshInvites() }

    var selectedTab by rememberSaveable(loggedIn) { mutableStateOf(if (loggedIn) Tab.VEHICLE else Tab.SETTINGS) }
    // The cloud only allows the owner to check or start vehicle updates.
    val canOpenVehicleUpdates = loggedIn && cfg.isOwner
    LaunchedEffect(widgetSheet, activeSelection) {
        if (widgetSheet != null) {
            if (widgetSheet.selection == activeSelection?.key) {
                showInbox = false
                selectedTab = Tab.VEHICLE
            } else consumeWidgetSheet()
        }
    }
    val page = if (selectedTab == Tab.UPDATES && !canOpenVehicleUpdates) Tab.SETTINGS else selectedTab
    LaunchedEffect(canOpenVehicleUpdates) {
        if (!canOpenVehicleUpdates && selectedTab == Tab.UPDATES) selectedTab = Tab.SETTINGS
    }
    var vehicleInfo by remember(activeSelection) { mutableStateOf<VehicleInfo?>(null) }
    LaunchedEffect(activeSelection, loggedIn, page) {
        if (!loggedIn || (page != Tab.VEHICLE && (page != Tab.SETTINGS || vehicleInfo != null))) return@LaunchedEffect
        val info = (deps.control.vehicleInfo() as? CallResult.Ok)?.value ?: return@LaunchedEffect
        if (activeSelection == null || WidgetSelection.from(deps.config.current()) != activeSelection ||
            info.vin != activeSelection.vin) return@LaunchedEffect
        vehicleInfo = info
        WidgetVehicle.rememberIdentity(context, activeSelection, info)
        info.nickName?.takeIf { it.isNotBlank() }?.let { name ->
            deps.config.update { current ->
                if (WidgetSelection.from(current) == activeSelection && current.carNickname.isBlank())
                    current.copy(carNickname = name) else current
            }
        }
    }
    val parent = page.parent
    var locationsFrom by rememberSaveable(loggedIn) { mutableStateOf(Tab.SECURITY) }
    val openLocations: () -> Unit = {
        locationsFrom = page
        selectedTab = Tab.LOCATIONS
    }
    val backTo = if (page == Tab.LOCATIONS) locationsFrom else parent
    if (showInbox) {
        Box(Modifier.fillMaxSize()) {
            InboxScreen(deps, onBack = { showInbox = false; refreshUnread() }, snackbar = snackbar)
            ThemedSnackbarHost(snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
        return
    }

    BackHandler(enabled = backTo != null) { backTo?.let { selectedTab = it } }

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        val rail = maxWidth >= 700.dp
        Row(Modifier.fillMaxSize()) {
            if (rail) VehicleNavigation(parent ?: page, update != null, rail = true) { selectedTab = it }
            Scaffold(
                modifier = Modifier.weight(1f),
                topBar = topBar@{
                    if (backTo != null) {
                        CenterAlignedTopAppBar(
                            title = { Text(stringResource(page.labelRes)) },
                            navigationIcon = {
                                IconButton(onClick = { selectedTab = backTo }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.nav_back))
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Brand.bg),
                        )
                        return@topBar
                    }
                    val connText = when { bleReady && loggedIn -> stringResource(R.string.nav_conn_ble_cloud); bleReady -> stringResource(R.string.nav_conn_ble); loggedIn -> stringResource(R.string.nav_conn_cloud); else -> stringResource(R.string.nav_conn_offline) }
                    val connColor = when { bleReady -> Brand.good; loggedIn -> Brand.accent; else -> Brand.faint }
                    val studio = Brand.isStudio
                    val barColor = if (studio) Brand.bg else MaterialTheme.colorScheme.surface
                    if (page == Tab.SETTINGS || (studio && page != Tab.VEHICLE)) {
                        Box(Modifier.fillMaxWidth().background(barColor).statusBarsPadding())
                        return@topBar
                    }
                    Row(
                        Modifier.fillMaxWidth().background(barColor)
                            .statusBarsPadding().padding(start = if (studio) 20.dp else 16.dp, end = 12.dp, top = if (studio) 4.dp else 6.dp, bottom = if (studio) 2.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!studio) {
                            BrandBadge(size = 36)
                            Spacer(Modifier.width(11.dp))
                        }
                        val multiCar = cfg.vehicles.size > 1
                        val showVehicleMenu = studio || multiCar
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                // Car name - a tappable dropdown when the account has more than one car.
                                // Studio: the name gives way (ellipsis) before the rename pencil is pushed off a narrow screen.
                                Box(if (studio) Modifier.weight(1f, fill = false) else Modifier) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = if (showVehicleMenu) Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .clickable(role = androidx.compose.ui.semantics.Role.Button) { showCarMenu = true } else Modifier,
                                    ) {
                                        Text(carName, fontWeight = FontWeight.Bold, fontSize = if (studio) 25.sp else 18.sp, fontFamily = Brand.display,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = if (studio) Modifier.weight(1f, fill = false) else Modifier)
                                        if (showVehicleMenu) Icon(Icons.Filled.ArrowDropDown, stringResource(if (multiCar) R.string.nav_switch_car_cd else R.string.vehicle_menu_label),
                                            tint = if (studio) Brand.text else Brand.accent, modifier = Modifier.size(22.dp))
                                    }
                                    DropdownMenu(expanded = showCarMenu, onDismissRequest = { showCarMenu = false }) {
                                        if (studio) DropdownMenuItem(
                                            text = { Text(stringResource(R.string.nav_rename_car_cd)) },
                                            onClick = { showCarMenu = false; renaming = true },
                                        )
                                        if (multiCar) cfg.vehicles.forEach { v ->
                                            val active = v.vin == cfg.vin
                                            val label = v.name.ifBlank { stringResource(R.string.nav_vin_masked, v.vin.takeLast(4)) }
                                            val prefix = if (active) stringResource(R.string.nav_active_prefix) else stringResource(R.string.nav_inactive_prefix)
                                            DropdownMenuItem(
                                                text = { Text(prefix + label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) },
                                                onClick = {
                                                    showCarMenu = false
                                                    if (!active) {
                                                        deps.config.setActiveVehicle(v.vin)
                                                        // Reload status + capabilities for the newly-active car.
                                                        deps.vehicleState.refreshAfterCommand()
                                                        deps.capabilities.reload()
                                                        snackbar(context.getString(R.string.nav_switched_to, label))
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                                if (!studio) IconButton(
                                    onClick = { renaming = true },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.Filled.Edit, stringResource(R.string.nav_rename_car_cd), tint = Brand.muted,
                                        modifier = Modifier.size(16.dp))
                                }
                            }
                            if (!studio) Text(if (cfg.vin.isNotBlank()) stringResource(R.string.nav_vin_masked, cfg.vin.takeLast(3)) else stringResource(R.string.nav_name_your_car_hint),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // Notifications bell with unread indicator. In Studio mode, show a calm accent dot instead
                        // of a loud red counter so stale history doesn't look like an active fault; the exact count
                        // remains in accessibility description and inside InboxScreen.
                        val messagesLabel = stringResource(R.string.nav_messages_cd)
                        val unreadCap = stringResource(R.string.nav_unread_cap)
                        val unreadLabel = if (unread > 99) unreadCap else "$unread"
                        Box {
                            Icon(
                                Icons.Filled.NotificationsNone,
                                if (unread > 0) "$messagesLabel ($unreadLabel)" else messagesLabel,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { showInbox = true }.padding(12.dp),
                            )
                            if (unread > 0) {
                                if (studio) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd)
                                            .offset(x = (-10).dp, y = 10.dp)
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(Brand.accent)
                                            .border(1.5.dp, barColor, CircleShape),
                                    )
                                } else {
                                    Box(
                                        Modifier.align(Alignment.TopEnd)
                                            .offset(x = 3.dp, y = (-1).dp)
                                            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Brand.crit)
                                            .border(1.5.dp, barColor, RoundedCornerShape(9.dp))
                                            .padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            unreadLabel,
                                            color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        val connShape = CircleShape
                        Row(
                            Modifier.clip(connShape)
                                .then(if (studio) Modifier.background(Brand.tint(connColor))
                                    .border(1.dp, connColor.copy(alpha = 0.42f), connShape)
                                else Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, connShape))
                                .let { m ->
                                    if (studio && loggedIn) m.clickable(role = Role.Button) { selectedTab = Tab.KEY } else m
                                }
                                .heightIn(min = if (studio) 36.dp else 0.dp)
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(connColor))
                            Text(connText, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                                color = if (studio) Brand.text else Color.Unspecified)
                        }
                    }
                },
                bottomBar = {
                    if (!rail) VehicleNavigation(parent ?: page, update != null, rail = false) { selectedTab = it }
                },
                snackbarHost = { ThemedSnackbarHost(snackbarHost) },
            ) { pad ->
                Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
                    val m = Modifier.widthIn(max = 704.dp).fillMaxSize()
                    Crossfade(targetState = page, animationSpec = tween(150), label = "tabCrossfade") { currentPage ->
                    VehicleTabContent(cfg.userId, cfg.vin, currentPage.name) {
                        when (currentPage) {
                            Tab.VEHICLE -> VehicleScreen(deps, snackbar, vehicleInfo, m, widgetSheet ?: securitySheet, {
                                if (widgetSheet != null) consumeWidgetSheet()
                                securitySheet = null
                            },
                                onFind = { findCarSelection = activeSelection?.key })
                            Tab.PARKING -> ParkingScreen(
                                deps, m, findEnabled = activeSelection != null && findModes.isNotEmpty(), finding = findingCar,
                                onFind = { findCarSelection = activeSelection?.key },
                            )
                            Tab.SECURITY -> SecurityScreen(deps, snackbar, m, onOpenLock = {
                                activeSelection?.let {
                                    securitySheet = com.openzeekr.app.WidgetSheetRequest(it.key, VehicleShortcut.LOCK.name)
                                    selectedTab = Tab.VEHICLE
                                }
                            }, onOpenDigitalKey = { selectedTab = Tab.KEY }, onOpenLocations = openLocations)
                            Tab.LOCATIONS -> SavedLocationsScreen(
                                locations = cfg.savedLocations,
                                fromKey = locationsFrom == Tab.KEY,
                                supportsSentry = com.openzeekr.app.net.model.SecurityControl.SENTRY.available(
                                    equipment.forVehicle(cfg.vin), cfg.isOwner),
                                currentLocation = deps.sentryAutoArm::currentLocation,
                                onChange = deps.config::changeLocation,
                                modifier = m,
                            )
                            Tab.SCHEDULE -> key(cfg.vin) { ScheduleScreen(deps, snackbar, m) }
                            Tab.KEY -> androidx.compose.foundation.layout.Box(m) {
                                SetupScreen(
                                    history = deps.proximity.history,
                                    proximityState = deps.proximity.state,
                                    insideExclusion = deps.parkedInKeyExclusion.collectAsState().value,
                                    provisioning = deps.provisioning,
                                    ble = deps.ble,
                                    config = deps.config,
                                    calib = deps.calibTest,
                                    onOpenLocations = openLocations,
                                    isProvisioned = { deps.dkIdentity.isProvisioned },
                                    dkId = remember(provisioned, prov.step, cfg.vin) { runCatching { deps.dkIdentity.credential()?.dkId }.getOrNull() },
                                    onRemoveKey = {
                                        // Revoke cloud-side (car forgets it) + wipe ALL local material + purge the watch.
                                        scope.launch {
                                            deps.provisioning.removeKey().onSuccess { removedId ->
                                                com.openzeekr.app.wear.PhoneKeyPush.purgeWatches(pushCtx, removedId)
                                                snackbar(pushCtx.getString(R.string.setup_key_removed))
                                            }.onFailure { snackbar(it.message ?: pushCtx.getString(R.string.result_unconfirmed)) }
                                        }
                                    },
                                    snackbar = snackbar,
                                )
                            }
                            Tab.UPDATES -> OtaScreen(deps, m)
                            Tab.ANDROID_AUTO -> AndroidAutoScreen(deps, m)
                            Tab.SETTINGS -> SettingsScreen(
                                deps, m, vehicleInfo,
                                onShowAppUpdate = { showUpdateManually = true },
                                onOpenAndroidAuto = { selectedTab = Tab.ANDROID_AUTO },
                                onOpenVehicleUpdates = if (canOpenVehicleUpdates) { { selectedTab = Tab.UPDATES } } else null,
                            )
                        }
                    }
                    }
                }
            }
        }
    }

    if (activeSelection != null && findCarSelection == activeSelection.key) {
        FindCarSheet(findModes, onDismiss = { findCarSelection = null }) { command ->
            findCarSelection = null
            if (!findingCar && WidgetSelection.from(deps.config.current()) == activeSelection) {
                findingCar = true
                scope.launch {
                    try {
                        val result = runVehicleAction(context, deps, activeSelection, command)
                        if (WidgetSelection.from(deps.config.current()) == activeSelection) {
                            val message = when (result) {
                                is CallResult.Ok -> context.getString(result.value)
                                is CallResult.Err -> result.message
                            }
                            snackbar(message)
                        }
                    } finally {
                        findingCar = false
                    }
                }
            }
        }
    }

    if (renaming) {
        val renameScope = rememberCoroutineScope()
        var draftName by remember { mutableStateOf(carName) }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val name = draftName.trim()
        AlertDialog(
            onDismissRequest = { if (!saving) renaming = false },
            title = { Text(stringResource(R.string.nav_name_car_title)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = draftName, enabled = !saving,
                        onValueChange = { draftName = it; error = null },
                        singleLine = true, label = { Text(stringResource(R.string.nav_car_name_label)) },
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && (activeSelection == null || name.isNotBlank()), onClick = {
                    if (saving) return@TextButton
                    saving = true
                    renameScope.launch {
                        try {
                            if (activeSelection != null) {
                                val result = deps.control.renameVehicle(name, vin = activeSelection.vin)
                                if (result is CallResult.Err) {
                                    error = context.getString(R.string.nav_rename_failed, result.message)
                                    return@launch
                                }
                            }
                            deps.config.update { current ->
                                if (current.vin != cfg.vin || WidgetSelection.from(current) != activeSelection) current
                                else current.copy(carNickname = name, vehicles = current.vehicles.map {
                                    if (it.vin == cfg.vin) it.copy(name = name) else it
                                })
                            }
                            renaming = false
                        } finally {
                            saving = false
                        }
                    }
                }) {
                    Text(stringResource(when {
                        saving -> R.string.sched_saving
                        error != null -> R.string.nav_retry_rename
                        else -> R.string.nav_save
                    }))
                }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { renaming = false }) { Text(stringResource(R.string.nav_cancel)) } },
        )
    }

    // Pending car-share invitation - accept/decline the first one; the rest surface in turn.
    acceptedInvite?.let { invite ->
        AlertDialog(
            onDismissRequest = { if (!inviteBusy) acceptedInvite = null },
            text = { Text(stringResource(R.string.nav_invite_sync_pending)) },
            confirmButton = { TextButton(enabled = !inviteBusy, onClick = { syncAccepted(invite, cfg) }) {
                Text(stringResource(R.string.nav_retry_rename))
            } },
            dismissButton = { TextButton(enabled = !inviteBusy, onClick = { acceptedInvite = null }) {
                Text(stringResource(R.string.app_update_close))
            } },
        )
    }
    invites.firstOrNull()?.takeIf { acceptedInvite == null }?.let { invite ->
        val respond: (Boolean) -> Unit = { accept ->
            val account = cfg
            inviteBusy = true
            scope.launch {
                when (val r = deps.share.respond(invite, accept)) {
                    is com.openzeekr.app.remote.CallResult.Ok -> {
                        deps.pendingInvites.value = deps.pendingInvites.value.filterNot { it.shareId == invite.shareId }
                        if (accept) {
                            syncAccepted(invite, account)
                            return@launch
                        }
                        snackbar(context.getString(R.string.nav_invite_declined))
                        deps.refreshInvites()
                    }
                    is com.openzeekr.app.remote.CallResult.Err -> snackbar(context.getString(R.string.nav_couldnt_respond, r.message))
                }
                inviteBusy = false
            }
        }
        AlertDialog(
            onDismissRequest = { if (!inviteBusy) deps.pendingInvites.value = deps.pendingInvites.value.drop(1) },   // dismiss = decide later
            title = { Text(stringResource(R.string.nav_car_shared_title)) },
            text = {
                Column {
                    val modelName = invite.model ?: stringResource(R.string.nav_a_zeekr)
                    val vinSuffix = invite.vin?.let { stringResource(R.string.nav_vin_dots, it.takeLast(4)) } ?: ""
                    Text(
                        modelName + vinSuffix,
                        fontWeight = FontWeight.SemiBold,
                    )
                    invite.ownerName?.let { Text(stringResource(R.string.nav_shared_by, it), fontSize = 13.sp, color = Brand.muted) }
                    invite.functionNames?.takeIf { it.isNotBlank() }
                        ?.let { Text(stringResource(R.string.nav_access, it), fontSize = 13.sp, color = Brand.muted) }
                    invite.endTime?.let {
                        Text(stringResource(R.string.nav_until, formatShareDate(it)), fontSize = 13.sp, color = Brand.muted)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.nav_accept_explainer),
                        fontSize = 12.sp, color = Brand.muted,
                    )
                }
            },
            confirmButton = { TextButton(enabled = !inviteBusy, onClick = { respond(true) }) { Text(stringResource(R.string.nav_accept)) } },
            dismissButton = { TextButton(enabled = !inviteBusy, onClick = { respond(false) }) { Text(stringResource(R.string.nav_decline)) } },
        )
    }

    // One-time "this is a passion project" note. Shown once after onboarding; dismissing it (either
    // button) sets the persisted flag so it never appears again.
    if (!cfg.supportNoteShown) {
        val dismiss = { deps.config.update { it.copy(supportNoteShown = true) } }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.nav_hello_title)) },
            text = {
                Text(
                    stringResource(R.string.zeekrmate_donation_info),
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        pushCtx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(REVOLUT_URL))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { snackbar(context.getString(R.string.nav_couldnt_open_link)) }
                    dismiss()
                }) { Text(stringResource(R.string.zeekrmate_donate)) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.nav_maybe_later)) } },
        )
    }
}

/** Donate/support link, shared by the one-time "hello" support note here and the Settings donate row. */
internal const val REVOLUT_URL = "https://revolut.me/emilimpd"

@Composable
internal fun VehicleTabContent(userId: String, vin: String, tab: String, content: @Composable () -> Unit) {
    key(userId, vin) {
        androidx.compose.runtime.saveable.rememberSaveableStateHolder().SaveableStateProvider(tab, content)
    }
}

/** Share end/expiry epoch (ms, or seconds) -> short local date. Tolerates seconds-precision values. */
private fun formatShareDate(epoch: Long): String {
    val ms = if (epoch < 100_000_000_000L) epoch * 1000 else epoch   // treat 10-digit values as seconds
    return java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(ms))
}

@Composable
internal fun VehicleNavigation(selected: Tab, settingsAttention: Boolean, rail: Boolean, onSelect: (Tab) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val surface = if (Brand.isStudio) Brand.bg else MaterialTheme.colorScheme.surface
    val indicator = if (Brand.isStudio) Brand.tint(Brand.accent) else Color.Transparent
    val destinations = Tab.entries.filter { it.parent == null }
    val selectTab: (Tab) -> Unit = { tab ->
        if (tab != selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onSelect(tab)
    }
    val icon: @Composable (Tab, Boolean) -> Unit = { tab, active ->
        Box {
            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(23.dp))
            if (tab == Tab.SETTINGS && settingsAttention && !active) {
                Box(Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape).background(Brand.accent))
            }
        }
    }
    val label: @Composable (Tab) -> Unit = { tab ->
        // Keep each destination on one line, even when the system text size is enlarged.
        AutoSizeText(
            stringResource(tab.labelRes), color = androidx.compose.material3.LocalContentColor.current,
            maxFontSize = 12.sp, minFontSize = with(androidx.compose.ui.platform.LocalDensity.current) { 11.dp.toSp() },
            fontWeight = if (tab == selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
    if (rail) {
        NavigationRail(containerColor = surface) {
            destinations.forEach { tab ->
                val active = tab == selected
                NavigationRailItem(
                    selected = active, onClick = { selectTab(tab) },
                    icon = { icon(tab, active) }, label = { label(tab) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = Brand.accent, selectedTextColor = Brand.accent,
                        indicatorColor = indicator, unselectedIconColor = Brand.muted, unselectedTextColor = Brand.muted,
                    ),
                )
            }
        }
    } else {
        Column {
            StudioDivider()
            NavigationBar(containerColor = surface, tonalElevation = 0.dp) {
                destinations.forEach { tab ->
                    val active = tab == selected
                    NavigationBarItem(
                        selected = active, onClick = { selectTab(tab) },
                        icon = { icon(tab, active) }, label = { label(tab) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Brand.accent, selectedTextColor = Brand.accent,
                            indicatorColor = indicator, unselectedIconColor = Brand.muted, unselectedTextColor = Brand.muted,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ThemedSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        val shape = MaterialTheme.shapes.small
        Snackbar(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).border(1.dp, Brand.line, shape),
            shape = shape,
            containerColor = Brand.surface2,
            contentColor = Brand.text,
        ) { Text(data.visuals.message) }
    }
}
