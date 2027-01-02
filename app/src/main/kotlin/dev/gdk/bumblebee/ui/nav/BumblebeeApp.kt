package dev.gdk.bumblebee.ui.nav

import android.Manifest
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.gdk.bumblebee.BuildConfig
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.MainActivity
import dev.gdk.bumblebee.share.SharePrompt
import dev.gdk.bumblebee.ui.ride.RideViewModel
import dev.gdk.bumblebee.ble.BikeBridgeService
import dev.gdk.bumblebee.ble.android.BlePermissions
import dev.gdk.bumblebee.gps.PhoneGps
import dev.gdk.bumblebee.ui.cockpit.CockpitScreen
import dev.gdk.bumblebee.ui.explorer.ExplorerScreen
import dev.gdk.bumblebee.ui.explorer.BadgesScreen
import dev.gdk.bumblebee.ui.explorer.CompareScreen
import dev.gdk.bumblebee.ui.explorer.Discover
import dev.gdk.bumblebee.ui.explorer.DnaScreen
import dev.gdk.bumblebee.ui.explorer.RecapPeriod
import dev.gdk.bumblebee.ui.explorer.RecordsScreen
import dev.gdk.bumblebee.ui.explorer.TerritoryScreen
import dev.gdk.bumblebee.ui.explorer.YearHeatScreen
import dev.gdk.bumblebee.ui.explorer.RecapScreen
import dev.gdk.bumblebee.ui.fuel.FuelLogScreen
import dev.gdk.bumblebee.ui.garage.documents.DocumentsScreen
import dev.gdk.bumblebee.ui.garage.CostsScreen
import dev.gdk.bumblebee.bike.BikeProfile
import dev.gdk.bumblebee.ui.bike.OnboardingScreen
import dev.gdk.bumblebee.ui.garage.GarageScreen
import dev.gdk.bumblebee.ui.garage.PassportScreen
import dev.gdk.bumblebee.ui.garage.GarageSettingsScreen
import dev.gdk.bumblebee.ui.garage.ServiceScreen
import dev.gdk.bumblebee.ui.hud.RiderHudScreen
import dev.gdk.bumblebee.ui.journey.JourneyScreen
import dev.gdk.bumblebee.ui.ride.RideScreen
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.gdk.bumblebee.data.local.SnapshotArchive
import dev.gdk.bumblebee.garage.GarageSnapshot
import dev.gdk.bumblebee.snapshot.SnapshotWidget
import dev.gdk.bumblebee.transfer.BringIn
import dev.gdk.bumblebee.transfer.TransferRepository
import dev.gdk.bumblebee.transfer.WidgetStore
import dev.gdk.bumblebee.ui.components.LocalMotion
import dev.gdk.bumblebee.ui.theme.Canvas
import dev.gdk.bumblebee.ui.transfer.TransferScreen
import dev.gdk.bumblebee.ui.transfer.TransferViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import dev.gdk.bumblebee.ui.theme.HudTheme
import dev.gdk.bumblebee.ui.theme.ScreenGutter

/** Portrait gutter (§2.4). Applied once around the nav host, not inside each screen. */
val ShellContentPadding = PaddingValues(horizontal = ScreenGutter)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun BumblebeeApp() {
    GpsBinder()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val navController = rememberNavController()
    val dashApp = LocalContext.current.applicationContext as DashApp

    /** Opens a ride from an Explorer screen in the Ride tab's detail. */
    fun openRideFromExplorer(id: Long) {
        dashApp.pendingRideId.value = id
        navController.navigate(Pillar.RIDE.route) {
            popUpTo(Pillar.COCKPIT.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    if (landscape) {
        HudTheme { RiderHudScreen() }
        return
    }
    val context = LocalContext.current
    var onboarding by remember { mutableStateOf(!BikeProfile(context).onboarded) }
    var pairAfterOnboarding by remember { mutableStateOf(false) }
    if (onboarding) {
        OnboardingScreen(firstRun = true, onDone = { pair ->
            pairAfterOnboarding = pair
            onboarding = false
        })
        return
    }
    LaunchedEffect(pairAfterOnboarding) {
        if (pairAfterOnboarding) {
            pairAfterOnboarding = false
            navController.navigate("garage/settings")
        }
    }
    val activity = context as? ComponentActivity
    val open by MainActivity.openRequests.collectAsState()
    val rideModel: RideViewModel? = activity?.let { viewModel(viewModelStoreOwner = it) }
    LaunchedEffect(open) {
        val request = open ?: return@LaunchedEffect
        MainActivity.openRequests.value = null
        val shareId = SharePrompt.parse(request)
        if (shareId != null) {
            navController.navigate(Pillar.RIDE.route) {
                popUpTo(Pillar.COCKPIT.route) { saveState = true }
                launchSingleTop = true
            }
            rideModel?.openShare(shareId)
            return@LaunchedEffect
        }
        // "ride:42" opens that ride.
        request.removePrefix("ride:").takeIf { request.startsWith("ride:") }?.toLongOrNull()?.let { id ->
            openRideFromExplorer(id)
            return@LaunchedEffect
        }
        val route = when (request) {
            "fuel" -> "fuel"
            "service" -> "garage/service"
            "transfer" -> "transfer"
            "garage" -> Pillar.GARAGE.route
            "ride" -> Pillar.RIDE.route
            "journey" -> Pillar.JOURNEY.route
            "explorer" -> Pillar.EXPLORER.route
            "cockpit" -> Pillar.COCKPIT.route
            else -> return@LaunchedEffect
        }
        navController.navigate(route) {
            popUpTo(Pillar.COCKPIT.route) { saveState = true }
            launchSingleTop = true
        }
    }
    Scaffold(
        containerColor = Canvas,
        bottomBar = {
            val backStack by navController.currentBackStackEntryAsState()
            val currentRoute = backStack?.destination?.route
            val coreRoute = when (currentRoute) {
                "fuel", "transfer", "garage/documents", "garage/service", "garage/settings", "garage/costs", "garage/passport", "garage/profile" -> Pillar.GARAGE.route
                else -> currentRoute
            }
            if (currentRoute?.startsWith("explorer/recap") != true) {
                CockpitCore(
                    currentRoute = coreRoute,
                    onSelect = { pillar ->
                        navController.navigate(pillar.route) {
                            popUpTo(Pillar.COCKPIT.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        val motion = LocalMotion.current
        SharedTransitionLayout(
            Modifier
                .padding(innerPadding)
                .padding(ShellContentPadding),
        ) {
            CompositionLocalProvider(LocalSharedScope provides this) {
                NavHost(
                    navController = navController,
                    startDestination = Pillar.COCKPIT.route,
                    enterTransition = { pillarEnter(motion) },
                    exitTransition = { pillarExit(motion) },
                    popEnterTransition = { pillarPopEnter(motion) },
                    popExitTransition = { pillarPopExit(motion) },
                ) {
                    Pillar.entries.forEach { pillar ->
                        composable(pillar.route) {
                            CompositionLocalProvider(LocalNavScope provides this) {
                                when (pillar) {
                                    Pillar.COCKPIT -> {
                                        val dash = LocalContext.current.applicationContext as DashApp
                                        fun openRideTab(rideId: Long?) {
                                            dash.pendingRideId.value = rideId
                                            navController.navigate(Pillar.RIDE.route) {
                                                popUpTo(Pillar.COCKPIT.route) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                        CockpitScreen(
                                            onStartRide = {
                                                navController.navigate(Pillar.JOURNEY.route) {
                                                    popUpTo(Pillar.COCKPIT.route) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            },
                                            onLiveRide = { openRideTab(null) },
                                            onOpenLastRide = { openRideTab(it) },
                                            onFuel = { navController.navigate("fuel") },
                                            onService = { navController.navigate("garage/service") },
                                            onSettings = { navController.navigate("garage/settings") },
                                        )
                                    }
                                    Pillar.JOURNEY -> JourneyScreen()
                                    Pillar.RIDE -> RideScreen(
                                        onOpenExplorer = {
                                            navController.navigate(Pillar.EXPLORER.route) {
                                                popUpTo(Pillar.COCKPIT.route) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                    )
                                    Pillar.EXPLORER -> ExplorerScreen(
                                        onOpenRecap = { year -> navController.navigate("explorer/recap/$year") },
                                        onOpenMonthRecap = { month -> navController.navigate("explorer/recap/${month.year}/${month.monthValue}") },
                                        onOpenDiscover = { navController.navigate(it.route) },
                                        onCompare = { a, b -> navController.navigate("explorer/compare/$a/$b") },
                                    )
                                    Pillar.GARAGE -> GarageScreen(
                                        onOpenFuel = { navController.navigate("fuel") },
                                        onOpenTransfer = { navController.navigate("transfer") },
                                        onOpenDocuments = { navController.navigate("garage/documents") },
                                        onOpenService = { navController.navigate("garage/service") },
                                        onOpenSettings = { navController.navigate("garage/settings") },
                                        onOpenCosts = { navController.navigate("garage/costs") },
                                        onOpenPassport = { navController.navigate("garage/passport") },
                                    )
                                }
                            }
                        }
                    }
                    screen("fuel") {
                        FuelLogScreen(onBack = { navController.popBackStack() })
                    }
                    screen("transfer") {
                        TransferRoute(onBack = { navController.popBackStack() })
                    }
                    screen("garage/documents") {
                        DocumentsScreen(onBack = { navController.popBackStack() })
                    }
                    screen("garage/service") {
                        ServiceScreen(onBack = { navController.popBackStack() })
                    }
                    screen("garage/costs") {
                        CostsScreen(onBack = { navController.popBackStack() })
                    }
                    screen("garage/passport") {
                        PassportScreen(onBack = { navController.popBackStack() }, onOpenRide = { openRideFromExplorer(it) })
                    }
                    screen("garage/profile") {
                        OnboardingScreen(firstRun = false, onDone = { pair ->
                            navController.popBackStack()
                            if (pair) navController.navigate("garage/settings")
                        })
                    }
                    screen("garage/settings") {
                        GarageSettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenProfile = { navController.navigate("garage/profile") },
                        )
                    }
                    screen(
                        route = "explorer/recap/{year}",
                        arguments = listOf(navArgument("year") { type = NavType.IntType }),
                    ) { entry ->
                        RecapScreen(
                            period = RecapPeriod.Year(entry.arguments?.getInt("year") ?: java.time.Year.now().value),
                            onBack = { navController.popBackStack() },
                        )
                    }
                    screen(Discover.RECORDS.route) {
                        RecordsScreen(onBack = { navController.popBackStack() }, onOpenRide = { openRideFromExplorer(it) })
                    }
                    screen(Discover.YEAR.route) {
                        YearHeatScreen(onBack = { navController.popBackStack() })
                    }
                    screen(Discover.TERRITORY.route) {
                        TerritoryScreen(onBack = { navController.popBackStack() }, onOpenRide = { openRideFromExplorer(it) })
                    }
                    screen(Discover.BADGES.route) {
                        BadgesScreen(onBack = { navController.popBackStack() })
                    }
                    screen(Discover.DNA.route) {
                        DnaScreen(onBack = { navController.popBackStack() })
                    }
                    screen(
                        route = "explorer/compare/{a}/{b}",
                        arguments = listOf(
                            navArgument("a") { type = NavType.LongType },
                            navArgument("b") { type = NavType.LongType },
                        ),
                    ) { entry ->
                        CompareScreen(
                            a = entry.arguments?.getLong("a") ?: 0L,
                            b = entry.arguments?.getLong("b") ?: 0L,
                            onBack = { navController.popBackStack() },
                        )
                    }
                    screen(
                        route = "explorer/recap/{year}/{month}",
                        arguments = listOf(
                            navArgument("year") { type = NavType.IntType },
                            navArgument("month") { type = NavType.IntType },
                        ),
                    ) { entry ->
                        val now = java.time.YearMonth.now()
                        RecapScreen(
                            period = RecapPeriod.Month(
                                java.time.YearMonth.of(
                                    entry.arguments?.getInt("year") ?: now.year,
                                    entry.arguments?.getInt("month") ?: now.monthValue,
                                ),
                            ),
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
            }
        }
    }
}

/**
 * A detail screen: shares its bounds with the card that opened it (same key as the route) and
 * tells the cards inside it which screen change they belong to.
 */
private fun NavGraphBuilder.screen(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable (NavBackStackEntry) -> Unit,
) {
    composable(route = route, arguments = arguments) { entry ->
        CompositionLocalProvider(LocalNavScope provides this) {
            Box(Modifier.fillMaxSize().sharedCard(route).background(Canvas)) {
                content(entry)
            }
        }
    }
}

@Composable
private fun TransferRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as DashApp
    val scope = rememberCoroutineScope()
    val repository = remember { dev.gdk.bumblebee.transfer.appTransferRepository(app) }
    val model: TransferViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return TransferViewModel(repository) as T
            }
        },
    )
    val backupPrefs = remember { dev.gdk.bumblebee.transfer.BackupPrefs(context) }
    suspend fun loadPack() {
        val preview = withContext(Dispatchers.IO) { repository.preview() }
        val last = backupPrefs.lastBackupMs
        val now = System.currentTimeMillis()
        model.onPackLoaded(
            preview,
            lastBackup = dev.gdk.bumblebee.snapshot.BackupNudge.ago(last, now, java.time.ZoneId.systemDefault()),
            stale = dev.gdk.bumblebee.snapshot.BackupNudge.isStale(last, now),
            known = true,
        )
    }
    val autoBackup = remember { dev.gdk.bumblebee.transfer.AutoBackup(app, repository, backupPrefs) }
    val folderRestore = remember { dev.gdk.bumblebee.transfer.FolderRestore(app, repository) }
    // A restore from a folder waiting on the rider's clash answer: the add-on still to bring in.
    val chain = remember { mutableStateOf<dev.gdk.bumblebee.transfer.FolderRestore.Pending?>(null) }
    suspend fun loadAuto() {
        val ui = withContext(Dispatchers.IO) { weeklyBackupUi(app, backupPrefs, autoBackup) }
        model.onAutoLoaded(ui)
    }
    LaunchedEffect(Unit) {
        loadPack()
        loadAuto()
    }
    val events = dev.gdk.bumblebee.transfer.TransferEvents { text, fraction -> model.onStep(text, fraction) }
    LaunchedEffect(model) {
        model.commits.collect { overwrite ->
            val bundle = model.pending ?: return@collect
            model.onStep(if (overwrite) "Bringing it in, replacing what clashed" else "Bringing it in, keeping what's here", null)
            try {
                val pending = chain.value
                chain.value = null
                val done = withContext(Dispatchers.IO) {
                    if (pending != null) folderRestore.finish(bundle, pending, overwrite, events) else repository.commit(bundle, overwrite, events)
                }
                model.onCommitted(done)
            } catch (error: Exception) {
                model.onCommitFailed(error.message ?: error.javaClass.simpleName)
            }
        }
    }
    fun backupNow() {
        scope.launch {
            model.onStarted("Packing for the backup folder")
            val out = withContext(Dispatchers.IO) {
                autoBackup.run(System.currentTimeMillis(), changesSinceLast = 1, force = true, events = events)
            }
            when (out) {
                is dev.gdk.bumblebee.transfer.AutoBackup.Outcome.Saved -> {
                    model.onExported(out.bytes, out.name)
                    model.onBackupSaved()
                }
                is dev.gdk.bumblebee.transfer.AutoBackup.Outcome.Failed -> model.onExportFailed(out.why)
                is dev.gdk.bumblebee.transfer.AutoBackup.Outcome.Skipped -> model.onExportFailed(out.why)
            }
            loadAuto()
        }
    }
    fun restoreFrom(tree: android.net.Uri) {
        scope.launch {
            model.onStarted("Bringing in from the backup folder")
            try {
                when (val opened = withContext(Dispatchers.IO) { folderRestore.open(tree, events) }) {
                    is dev.gdk.bumblebee.transfer.FolderRestore.Opened.Failed -> model.onCommitFailed(opened.message)
                    is dev.gdk.bumblebee.transfer.FolderRestore.Opened.Ready -> {
                        opened.names.forEach { model.onStep("Found $it", null) }
                        when (val result = opened.result) {
                            is BringIn.Ready -> {
                                model.onInspected(result)
                                val done = withContext(Dispatchers.IO) { folderRestore.finish(result.bundle, opened.pending, false, events) }
                                model.onCommitted(done)
                            }
                            is BringIn.Held -> {
                                chain.value = opened.pending
                                model.onInspected(result)
                            }
                            is BringIn.Failed -> model.onInspected(result)
                        }
                    }
                }
            } catch (error: Throwable) {
                model.onCommitFailed(error.message ?: error.javaClass.simpleName)
            }
        }
    }
    // What the folder picker is for: weekly backups, or a restore.
    val folderFor = remember { mutableStateOf("backup") }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        if (folderFor.value == "restore") {
            restoreFrom(uri)
        } else {
            backupPrefs.folderUri = uri.toString()
            backupNow()
        }
    }
    // A zip, so file managers and cloud drives treat it as a normal file rather than ".bin".
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            model.onStarted("Packing")
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { repository.writeTo(it, events) }
                        ?: error("Android didn't let the app write there")
                }
                backupPrefs.lastBackupMs = System.currentTimeMillis()
                model.onExported(bytes, displayName(context, uri) ?: "the pack")
                model.onBackupSaved()
            } catch (error: Throwable) {
                // Don't leave an empty or half-written file behind.
                withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } }
                model.onExportFailed(error.message ?: error.javaClass.simpleName)
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            model.onStarted("Bringing in ${displayName(context, uri) ?: "the pack"}")
            try {
                val size = withContext(Dispatchers.IO) { fileSize(context, uri) }
                val result = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { raw ->
                        val counted = ProgressInputStream(raw, size) { model.onRead(it) }
                        repository.inspect(counted, events)
                    }
                } ?: error("Couldn't open that file")
                when (result) {
                    is BringIn.Ready -> {
                        model.onInspected(result)
                        val done = withContext(Dispatchers.IO) { repository.commit(result.bundle, false, events) }
                        model.onCommitted(done)
                    }
                    is BringIn.Held -> model.onInspected(result)
                    is BringIn.Failed -> model.onInspected(result)
                }
            } catch (error: Throwable) {
                model.onCommitFailed(error.message ?: error.javaClass.simpleName)
            }
        }
    }
    val stamp = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
    TransferScreen(
        model = model,
        onBack = onBack,
        onSave = { save.launch("bumblebee-backup-$stamp.zip") },
        onOpen = { open.launch(arrayOf("*/*")) },
        folder = dev.gdk.bumblebee.ui.transfer.FolderActions(
            pick = {
                folderFor.value = "backup"
                pickFolder.launch(null)
            },
            backupNow = ::backupNow,
            turnOff = {
                backupPrefs.turnOff()
                scope.launch { loadAuto() }
            },
            restore = {
                folderFor.value = "restore"
                pickFolder.launch(null)
            },
            deleteOlder = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val folder = autoBackup.folder() ?: return@withContext
                        val entries = runCatching { folder.list() }.getOrDefault(emptyList())
                        val old = dev.gdk.bumblebee.snapshot.BackupChain.superseded(entries.map { it.name }).toSet()
                        entries.filter { it.name in old }.forEach { folder.delete(it.uri) }
                    }
                    loadAuto()
                }
            },
        ),
    )
}

/** The weekly backup card's state: the folder, the last save, and older files it could tidy. */
private fun weeklyBackupUi(
    app: DashApp,
    prefs: dev.gdk.bumblebee.transfer.BackupPrefs,
    auto: dev.gdk.bumblebee.transfer.AutoBackup,
): dev.gdk.bumblebee.ui.transfer.AutoBackupUi {
    val folder = auto.folder()
        ?: return dev.gdk.bumblebee.ui.transfer.AutoBackupUi(
            on = false,
            folder = null,
            line = "Off. Choose a folder and the app saves a full pack there, then a small add-on each week " +
                "while the phone charges. Pick a folder off the phone if your file picker offers one (a cloud app " +
                "or SD card); a folder on the phone won't survive losing it.",
        )
    val name = runCatching { folder.label() }.getOrNull() ?: "your folder"
    val entries = runCatching { folder.list() }.getOrNull()
    val older = entries?.let { list ->
        val old = dev.gdk.bumblebee.snapshot.BackupChain.superseded(list.map { it.name }).toSet()
        list.filter { it.name in old }
    }.orEmpty()
    val last = prefs.lastAutoMs?.let {
        dev.gdk.bumblebee.snapshot.BackupNudge.ago(it, System.currentTimeMillis(), java.time.ZoneId.systemDefault())
    }
    val note = prefs.lastAutoNote
    val line = buildString {
        append("Saves to $name every week while charging.")
        if (last != null) append(" Last save $last.")
        if (note != null) append(" $note.")
        if (entries == null) append(" The app can't open the folder now; choose it again.")
    }
    return dev.gdk.bumblebee.ui.transfer.AutoBackupUi(
        on = true,
        folder = name,
        line = line,
        olderFiles = older.size,
        olderBytes = older.sumOf { it.bytes.coerceAtLeast(0L) },
    )
}

private fun displayName(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

private fun fileSize(context: android.content.Context, uri: android.net.Uri): Long = runCatching {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
    } ?: -1L
}.getOrDefault(-1L)

/** Reports how much of a file of [size] bytes has been read, a few times a second at most. */
private class ProgressInputStream(input: java.io.InputStream, private val size: Long, private val onFraction: (Float) -> Unit) : java.io.FilterInputStream(input) {
    private var count = 0L
    private var lastReport = 0L

    override fun read(): Int = super.read().also { if (it >= 0) moved(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) moved(it.toLong()) }

    private fun moved(n: Long) {
        count += n
        val now = System.currentTimeMillis()
        if (size > 0 && now - lastReport > 150) {
            lastReport = now
            onFraction((count.toFloat() / size).coerceIn(0f, 1f))
        }
    }
}

/**
 * Asks for location once and starts the bike service when it may run. Android 12+ wants precise
 * and approximate asked for together (some phones ignore a precise-only ask). Ride tracks need
 * precise; with approximate only the service still runs for the bike link, and Settings shows
 * the location permission as missing.
 */
@Composable
private fun GpsBinder() {
    val context = LocalContext.current
    val gps = remember { PhoneGps(context) }
    fun anyLocation() = gps.hasPermission() ||
        androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    // A saved bike needs Nearby devices to link. After a reinstall that restores a backup the bike
    // comes back but the permission does not, so ask for it here too, not only in Garage.
    fun bikeSaved() = !(context.applicationContext as DashApp).prefs.bikeMac.isNullOrBlank()
    var granted by remember { mutableStateOf(anyLocation()) }
    var nearby by remember { mutableStateOf(BlePermissions.canConnect(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = anyLocation()
        nearby = BlePermissions.canConnect(context)
    }
    LaunchedEffect(Unit) {
        val ask = buildList {
            if (!granted) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (!nearby && bikeSaved()) addAll(BlePermissions.nearby)
        }
        if (ask.isNotEmpty()) launcher.launch(ask.toTypedArray())
    }
    LaunchedEffect(granted, nearby) {
        if (!granted && !nearby) return@LaunchedEffect
        // Starting again after Nearby devices is allowed retries the saved bike's link.
        BikeBridgeService.start(context)
    }
}
