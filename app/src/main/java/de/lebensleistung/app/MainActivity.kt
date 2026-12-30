package de.lebensleistung.app

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import de.lebensleistung.app.data.*
import de.lebensleistung.app.domain.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = Room.databaseBuilder(applicationContext, TrainingDatabase::class.java, "lebensleistung.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
        val store = SettingsStore(applicationContext)
        val vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(applicationContext, db, store) as T
        })[AppViewModel::class.java]
        val openSummary = intent.getBooleanExtra("show_day_summary", false)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8FD3B2), secondary = Color(0xFFB7C7FF))) { App(vm, openSummary) } }
    }
}

data class DashboardState(val entries: List<TrainingEntry>, val settings: AppSettings, val today: LocalDate, val exercise: Exercise, val todayCount: Int, val goal: Int) {
    val remaining get() = (goal - todayCount).coerceAtLeast(0)
    val completed get() = todayCount >= goal
}
private data class ReminderSchedule(val enabled: Boolean, val hour: Int, val minute: Int, val lastReminderDate: String)

@SuppressLint("StaticFieldLeak")
class AppViewModel(private val context: android.content.Context, private val db: TrainingDatabase, private val store: SettingsStore) : ViewModel() {
    private val dao = db.trainingDao()
    val entries = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val dailyNotes = db.dailyNoteDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val settings = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val initialSettings = store.settings.map<AppSettings, AppSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val todayTicker = flow { while (true) { emit(LocalDate.now()); delay(60_000) } }
    val dashboard = combine(entries, settings, todayTicker) { rows, cfg, today ->
        val exercise = Exercise.entries[cfg.exerciseIndex.coerceIn(0, 3)]
        val count = rows.count { it.exercise == exercise.name && dayOf(it.performedAtMillis) == today }
        DashboardState(rows, cfg, today, exercise, count, cfg.goalFor(today))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DashboardState(emptyList(), AppSettings(), LocalDate.now(), Exercise.WIDE_PUSH_UP, 0, 3))
    private val backupManager get() = BackupManager(context, db, store)
    val firstRepeat = kotlinx.coroutines.flow.MutableSharedFlow<Exercise>(extraBufferCapacity = 1)

    init {
        viewModelScope.launch { store.settings.map { ReminderSchedule(it.reminderEnabled && !it.paused, it.reminderHour, it.reminderMinute, it.lastReminderDate) }.distinctUntilChanged().collect { cfg ->
            if (!cfg.enabled) androidx.work.WorkManager.getInstance(context).cancelUniqueWork("daily-reminder")
            else ReminderWorker.scheduleNext(context, cfg.hour, cfg.minute, cfg.lastReminderDate)
        } }
        viewModelScope.launch { while (true) { store.advanceRotationIfNeeded(); delay(60_000) } }
    }

    fun save(exercise: Exercise, reps: Int, seconds: Long, note: String = "") = viewModelScope.launch {
        require(reps >= 0 && seconds >= 0 && ((reps > 0) xor (seconds > 0)))
        val hadRepeat = reps > 0 && dao.getAll().any { it.exercise == exercise.name && it.repetitions > 0 }
        val now = System.currentTimeMillis()
        dao.insert(TrainingEntry(UUID.randomUUID().toString(), exercise.name, now, reps, seconds, now, now, note.trim()))
        if (reps > 0 && !hadRepeat && !store.hasCelebratedFirstRepeat(exercise.ordinal)) {
            store.markFirstRepeatCelebrated(exercise.ordinal)
            firstRepeat.emit(exercise)
        }
        val cfg = store.current(); val today = LocalDate.now()
        if (!cfg.paused && exercise.ordinal == cfg.exerciseIndex && cfg.completedDate != today.toString()) {
            val count = dao.getAll().count { it.exercise == exercise.name && dayOf(it.performedAtMillis) == today }
            if (count >= cfg.goalFor(today)) store.setCompletedDate(today.toString())
        }
    }
    fun edit(entry: TrainingEntry, exercise: Exercise, reps: Int, seconds: Long, performedAt: Long, note: String) = viewModelScope.launch {
        require(reps >= 0 && seconds >= 0 && ((reps > 0) xor (seconds > 0)))
        dao.update(entry.copy(exercise = exercise.name, repetitions = reps, holdSeconds = seconds, performedAtMillis = performedAt, note = note.trim(), updatedAtMillis = System.currentTimeMillis()))
    }
    fun delete(entry: TrainingEntry) = viewModelScope.launch { dao.delete(entry) }
    fun saveDailyNote(date: LocalDate, note: String) = viewModelScope.launch { db.dailyNoteDao().upsert(DailyNote(date.toString(), note.trim(), System.currentTimeMillis())) }
    fun setGoal(value: Int) = viewModelScope.launch { store.setGoal(value) }
    fun setReminder(enabled: Boolean) = viewModelScope.launch { store.setReminder(enabled) }
    fun setReminderTime(hour: Int, minute: Int) = viewModelScope.launch { store.setReminderTime(hour, minute) }
    fun pause(value: Boolean) = viewModelScope.launch { store.setPaused(value) }
    fun setIntroSeen() = viewModelScope.launch { store.setIntroSeen() }
    fun startStopwatch() = viewModelScope.launch {
        val boot = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
        store.startStopwatch(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot)
    }
    fun stopStopwatch() = viewModelScope.launch { store.stopStopwatch() }
    fun export(uri: android.net.Uri, onDone: (String?) -> Unit) = viewModelScope.launch { onDone(runCatching { backupManager.export(uri); null }.exceptionOrNull()?.message) }
    fun import(uri: android.net.Uri, onDone: (String?) -> Unit) = viewModelScope.launch { onDone(runCatching { backupManager.importReplace(uri); null }.exceptionOrNull()?.message) }
    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
}

private enum class Screen(@StringRes val label: Int) {
    TRAINING(R.string.today), LIFE(R.string.history), PROGRESS(R.string.progress), SETTINGS(R.string.settings);
    val route get() = name.lowercase()
}

@Composable private fun App(vm: AppViewModel, openSummary: Boolean) {
    val settings by vm.settings.collectAsState()
    val initialSettings by vm.initialSettings.collectAsState()
    val navController = rememberNavController()
    val currentBackStack by navController.currentBackStackEntryAsState()
    val selected = Screen.entries.firstOrNull { it.route == currentBackStack?.destination?.route } ?: Screen.TRAINING
    var showIntro by remember { mutableStateOf(false) }
    var celebrate by remember { mutableStateOf<Exercise?>(null) }
    LaunchedEffect(initialSettings?.introSeen) {
        if (initialSettings != null && initialSettings?.introSeen == false) showIntro = true
    }
    LaunchedEffect(vm) { vm.firstRepeat.collect { celebrate = it } }
    Scaffold(bottomBar = { NavigationBar {
        Screen.entries.forEach { s ->
            NavigationBarItem(selected = selected == s, onClick = { navController.navigate(s.route) { launchSingleTop = true; restoreState = true; popUpTo(navController.graph.startDestinationId) { saveState = true } } }, icon = { Text(when (s) { Screen.TRAINING -> "●"; Screen.LIFE -> "✦"; Screen.PROGRESS -> "↗"; Screen.SETTINGS -> "⚙" }) }, label = { Text(stringResource(s.label)) })
        }
    } }) { padding -> Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
        NavHost(navController, startDestination = Screen.TRAINING.route, modifier = Modifier.fillMaxSize()) {
            composable(Screen.TRAINING.route) { TrainingScreen(vm, openSummary) }
            composable(Screen.LIFE.route) { LifeScreen(vm) }
            composable(Screen.PROGRESS.route) { ProgressScreen(vm) }
            composable(Screen.SETTINGS.route) { SettingsScreen(vm, onShowIntro = { showIntro = true }) }
        }
    } }
    if (showIntro) IntroDialog(onDone = { vm.setIntroSeen(); showIntro = false }, onSkip = { showIntro = false })
    celebrate?.let { exercise -> AlertDialog(onDismissRequest = { celebrate = null }, title = { Text(stringResource(R.string.first_rep_title)) }, text = { Text(stringResource(R.string.first_rep_body, stringResource(exercise.titleRes))) }, confirmButton = { TextButton(onClick = { celebrate = null }) { Text(stringResource(R.string.continue_label)) } }) }
}

@Composable private fun TrainingScreen(vm: AppViewModel, openSummary: Boolean) {
    val state by vm.dashboard.collectAsState()
    val settings by vm.settings.collectAsState()
    val dailyNotes by vm.dailyNotes.collectAsState()
    var repsText by remember { mutableStateOf("") }
    val reps = repsText.toIntOrNull() ?: 0
    var holdSeconds by remember { mutableLongStateOf(0) }
    var note by remember { mutableStateOf("") }
    var correcting by remember { mutableStateOf<TrainingEntry?>(null) }
    var showSummary by remember { mutableStateOf(openSummary) }
    var dayNote by remember(state.today) { mutableStateOf(dailyNotes.firstOrNull { it.date == state.today.toString() }?.note.orEmpty()) }
    var timerNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val timerStart = settings.stopwatchStartedAt
    LaunchedEffect(timerStart) { while (timerStart > 0L) { timerNow = System.currentTimeMillis(); kotlinx.coroutines.delay(250) } }
    val bootNow = android.provider.Settings.Global.getInt(androidx.compose.ui.platform.LocalContext.current.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
    val elapsed = if (timerStart > 0) {
        val ms = if (bootNow == settings.stopwatchBootCount && settings.stopwatchElapsedStart > 0) SystemClock.elapsedRealtime() - settings.stopwatchElapsedStart else timerNow - timerStart
        (ms / 1000).coerceAtLeast(0)
    } else holdSeconds
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(18.dp))
        if (settings.paused) {
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp)) { Text(stringResource(R.string.paused_title), style = MaterialTheme.typography.titleLarge); Text(stringResource(R.string.pause_rest)); Button(onClick = { vm.pause(false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.resume)) } } }
        } else {
            Text(stringResource(R.string.day_number, state.exercise.ordinal + 1), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(state.exercise.titleRes), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(pluralStringResource(R.plurals.today_count, state.goal, state.todayCount, state.goal), style = MaterialTheme.typography.titleMedium)
            Text(if (state.completed) stringResource(R.string.goal_reached_extra) else pluralStringResource(R.plurals.goal_remaining, state.remaining, state.remaining), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(state.exercise.cueRes), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(stringResource(R.string.reps), style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(onClick = { repsText = (reps - 1).coerceAtLeast(0).toString() }, modifier = Modifier.size(58.dp)) { Text("−", style = MaterialTheme.typography.headlineMedium) }
                OutlinedTextField(value = repsText, onValueChange = { value ->
                    val digits = value.filter(Char::isDigit)
                    repsText = if (digits.isNotEmpty() || value.isEmpty()) digits.take(7) else parseSpokenRepetitions(value)?.toString() ?: repsText
                }, modifier = Modifier.width(125.dp).padding(horizontal = 14.dp), textStyle = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
                FilledTonalButton(onClick = { repsText = (reps + 1).coerceAtMost(9999999).toString() }, modifier = Modifier.size(58.dp)) { Text("+", style = MaterialTheme.typography.headlineMedium) }
            }
            if (reps == 0) {
            Text(stringResource(R.string.hold_question), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatDuration(elapsed), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::startStopwatch, enabled = timerStart == 0L) { Text(stringResource(R.string.start)) }
                    Button(onClick = { holdSeconds = elapsed.coerceAtLeast(1); vm.stopStopwatch() }, enabled = timerStart > 0) { Text(stringResource(R.string.stop)) }
                    TextButton(onClick = { holdSeconds = 0; vm.stopStopwatch() }, enabled = timerStart > 0 || holdSeconds > 0) { Text(stringResource(R.string.cancel)) }
                }
            }
            OutlinedTextField(value = note, onValueChange = { note = it.take(500) }, label = { Text(stringResource(R.string.optional_note)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Button(onClick = { vm.save(state.exercise, reps, if (reps == 0) holdSeconds else 0, note); repsText = ""; holdSeconds = 0; note = ""; vm.stopStopwatch() }, modifier = Modifier.fillMaxWidth(), enabled = reps > 0 || holdSeconds > 0) { Text(stringResource(R.string.save)) }
            Text(stringResource(R.string.encouragement), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { dayNote = dailyNotes.firstOrNull { it.date == state.today.toString() }?.note.orEmpty(); showSummary = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.day_close)) }
        }
        state.entries.firstOrNull()?.let { latest ->
            OutlinedButton(onClick = { correcting = latest }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.correct_latest)) }
        }
    }
    if (showSummary) AlertDialog(onDismissRequest = { showSummary = false }, title = { Text(stringResource(R.string.day_close_title)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(pluralStringResource(R.plurals.day_count_detail, state.goal, stringResource(state.exercise.titleRes), state.todayCount, state.goal))
            Text(if (state.completed) stringResource(R.string.day_done) else pluralStringResource(R.plurals.day_open, state.remaining, state.remaining))
            OutlinedTextField(value = dayNote, onValueChange = { dayNote = it.take(1000) }, label = { Text(stringResource(R.string.optional_day_note)) }, minLines = 2)
        }
    }, confirmButton = { TextButton(onClick = { vm.saveDailyNote(state.today, dayNote); showSummary = false }) { Text(stringResource(R.string.day_close_save)) } }, dismissButton = { TextButton(onClick = { showSummary = false }) { Text(stringResource(R.string.back_training)) } })
    correcting?.let { row -> EditEntryDialog(row, onDismiss = { correcting = null }, onSave = { exercise, reps, seconds, performedAt, note -> vm.edit(row, exercise, reps, seconds, performedAt, note); correcting = null }) }
}

@Composable private fun LifeScreen(vm: AppViewModel) {
    val entries by vm.entries.collectAsState()
    var selected by remember { mutableStateOf<TrainingEntry?>(null) }
    var deleting by remember { mutableStateOf<TrainingEntry?>(null) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 22.dp)) {
        item { Text(stringResource(R.string.life_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text(stringResource(R.string.life_subtitle), modifier = Modifier.padding(vertical = 5.dp)) }
        items(Exercise.entries) { exercise ->
            val own = entries.filter { it.exercise == exercise.name }
            val totalReps = own.sumOf { it.repetitions }; val totalHold = own.sumOf { it.holdSeconds }
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(exercise.titleRes), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(pluralStringResource(R.plurals.total_reps, totalReps, totalReps), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.total_hold, formatDuration(totalHold)))
                Text(stringResource(R.string.record_line, own.maxOfOrNull { it.repetitions } ?: 0, formatDuration(own.maxOfOrNull { it.holdSeconds } ?: 0)), style = MaterialTheme.typography.bodySmall)
                Text("${own.size} ${stringResource(R.string.entries)}", style = MaterialTheme.typography.bodySmall)
            } }
        }
        item { Text(stringResource(R.string.recent_sessions), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp)) }
        items(entries.take(100), key = { it.id }) { row -> EntryRow(row, onEdit = { selected = row }, onDelete = { deleting = row }) }
    }
    selected?.let { row -> EditEntryDialog(row, onDismiss = { selected = null }, onSave = { exercise, reps, seconds, performedAt, note -> vm.edit(row, exercise, reps, seconds, performedAt, note); selected = null }) }
    deleting?.let { row -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.delete_title)) }, text = { Text(stringResource(R.string.delete_body)) }, confirmButton = { TextButton(onClick = { vm.delete(row); deleting = null }) { Text(stringResource(R.string.delete)) } }, dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } }) }
}

@Composable private fun EntryRow(entry: TrainingEntry, onEdit: (() -> Unit)? = null, onDelete: (() -> Unit)? = null) {
    val exercise = Exercise.valueOf(entry.exercise)
    ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${Instant.ofEpochMilli(entry.performedAtMillis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm"))} · ${stringResource(exercise.titleRes)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(if (entry.repetitions > 0) pluralStringResource(R.plurals.entry_reps, entry.repetitions, entry.repetitions) else stringResource(R.string.entry_hold, formatDuration(entry.holdSeconds)), style = MaterialTheme.typography.bodySmall)
        if (entry.note.isNotBlank()) Text(entry.note, style = MaterialTheme.typography.bodySmall)
        if (onEdit != null || onDelete != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onEdit != null) OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.edit)) }
            if (onDelete != null) TextButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
        }
    } }
}

@Composable private fun EditEntryDialog(entry: TrainingEntry, onDismiss: () -> Unit, onSave: (Exercise, Int, Long, Long, String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var exercise by remember { mutableStateOf(Exercise.valueOf(entry.exercise)) }
    var repsText by remember { mutableStateOf(entry.repetitions.toString()) }
    var secondsText by remember { mutableStateOf(entry.holdSeconds.toString()) }
    var performedAt by remember { mutableLongStateOf(entry.performedAtMillis) }
    var note by remember { mutableStateOf(entry.note) }
    var error by remember { mutableStateOf("") }
    val currentTime = Instant.ofEpochMilli(performedAt).atZone(ZoneId.systemDefault()).toLocalDateTime()
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.edit_entry)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Exercise.entries.forEach { FilterChip(selected = exercise == it, onClick = { exercise = it }, label = { Text(stringResource(it.titleRes)) }) }
            Text(stringResource(R.string.entry_timestamp, currentTime.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")), currentTime.format(DateTimeFormatter.ofPattern("HH:mm"))))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = {
                    android.app.DatePickerDialog(context, { _, year, month, day ->
                        val local = Instant.ofEpochMilli(performedAt).atZone(ZoneId.systemDefault()).toLocalDateTime()
                        performedAt = local.withYear(year).withMonth(month + 1).withDayOfMonth(day).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }, currentTime.year, currentTime.monthValue - 1, currentTime.dayOfMonth).show()
                }) { Text(stringResource(R.string.select_date)) }
                TextButton(onClick = {
                    val local = Instant.ofEpochMilli(performedAt).atZone(ZoneId.systemDefault()).toLocalDateTime()
                    TimePickerDialog(context, { _, hour, minute ->
                        val updated = local.withHour(hour).withMinute(minute)
                        performedAt = updated.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }, local.hour, local.minute, true).show()
                }) { Text(stringResource(R.string.select_time)) }
            }
            OutlinedTextField(value = repsText, onValueChange = { repsText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.reps_label)) }, singleLine = true)
            OutlinedTextField(value = secondsText, onValueChange = { secondsText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.hold_seconds)) }, singleLine = true)
            OutlinedTextField(value = note, onValueChange = { note = it.take(500) }, label = { Text(stringResource(R.string.note)) })
            if (error.isNotBlank()) Text(stringResource(R.string.invalid_performance), color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = { TextButton(onClick = {
        val r = repsText.toIntOrNull() ?: 0; val s = secondsText.toLongOrNull() ?: 0L
        if ((r > 0) xor (s > 0)) onSave(exercise, r, s, performedAt, note) else error = "invalid"
    }) { Text(stringResource(R.string.save_changes)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable private fun ProgressScreen(vm: AppViewModel) {
    val entries by vm.entries.collectAsState()
    var exercise by remember { mutableStateOf(Exercise.WIDE_PUSH_UP) }
    val own = entries.filter { it.exercise == exercise.name }.sortedBy { it.performedAtMillis }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 20.dp)) {
        item { Text(stringResource(R.string.progress_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Exercise.entries.forEach { FilterChip(selected = exercise == it, onClick = { exercise = it }, label = { Text("${it.ordinal + 1}") }) } } }
        item { Text(stringResource(exercise.titleRes), style = MaterialTheme.typography.titleLarge) }
        item { Text(stringResource(R.string.reps_per_session), style = MaterialTheme.typography.titleMedium); TrendChart(own.map { it.repetitions.toFloat() }) }
        item { Text(stringResource(R.string.hold_per_session), style = MaterialTheme.typography.titleMedium); TrendChart(own.map { it.holdSeconds.toFloat() }) }
        item { Text(stringResource(R.string.progress_stats, own.size, own.maxOfOrNull { it.repetitions } ?: 0, formatDuration(own.maxOfOrNull { it.holdSeconds } ?: 0)), style = MaterialTheme.typography.bodySmall) }
        items(own.reversed(), key = { it.id }) { EntryRow(it) }
    }
}

@Composable private fun TrendChart(values: List<Float>) {
    if (values.isEmpty()) { Text(stringResource(R.string.no_entries), modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); return }
    Canvas(Modifier.fillMaxWidth().height(150.dp).padding(vertical = 8.dp)) {
        val left = 8f; val right = size.width - 8f; val top = 8f; val bottom = size.height - 8f
        repeat(3) { i -> val y = top + (bottom - top) * i / 2f; drawLine(Color.Gray.copy(alpha = .25f), Offset(left, y), Offset(right, y), 1f) }
        val max = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
        val points = values.mapIndexed { i, value -> Offset(if (values.size == 1) (left + right) / 2 else left + (right-left)*i/(values.size-1), bottom - (bottom-top)*(value/max)) }
        points.zipWithNext().forEach { (a,b) -> drawLine(Color(0xFF8FD3B2), a, b, 4f, cap = StrokeCap.Round) }
        points.forEach { drawCircle(Color(0xFF8FD3B2), 5f, it) }
    }
}

@Composable private fun SettingsScreen(vm: AppViewModel, onShowIntro: () -> Unit) {
    val state by vm.dashboard.collectAsState(); val settings by vm.settings.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val exportedMessage = stringResource(R.string.exported)
    val importedMessage = stringResource(R.string.imported)
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) vm.setReminder(true) }
    var showGuides by remember { mutableStateOf(false) }; var showInfo by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<android.net.Uri?>(null) }; var message by remember { mutableStateOf("") }
    val createExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) vm.export(uri) { err -> message = err ?: exportedMessage } }
    val chooseImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) pendingImport = uri }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 20.dp)) {
        item { Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Text(stringResource(R.string.daily_goal), style = MaterialTheme.typography.titleMedium); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { (2..5).forEach { FilterChip(selected = (settings.pendingGoal ?: state.goal) == it, onClick = { vm.setGoal(it) }, label = { Text("$it") }) } }; Text(stringResource(R.string.goal_tomorrow), style = MaterialTheme.typography.bodySmall) }
        item { HorizontalDivider() }
        item { Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Column { Text(stringResource(R.string.daily_reminder), style = MaterialTheme.typography.titleMedium); Text(stringResource(R.string.time_at, "%02d:%02d".format(settings.reminderHour, settings.reminderMinute))) }; Switch(checked = settings.reminderEnabled, onCheckedChange = { enabled ->
            if (enabled && Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else vm.setReminder(enabled)
        }) } }
        item { OutlinedButton(onClick = { TimePickerDialog(context, { _, h, m -> vm.setReminderTime(h,m) }, settings.reminderHour, settings.reminderMinute, true).show() }, enabled = settings.reminderEnabled, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.change_reminder_time)) } }
        item { Button(onClick = { vm.pause(!settings.paused) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (settings.paused) R.string.resume else R.string.pause_training)) } }
        item { OutlinedButton(onClick = { createExport.launch("lebensleistung-sicherung.json") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.export_data)) } }
        item { OutlinedButton(onClick = { chooseImport.launch(arrayOf("application/json", "text/*")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_data)) } }
        item { OutlinedButton(onClick = { showGuides = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.guides)) } }
        item { OutlinedButton(onClick = onShowIntro, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_intro)) } }
        item { TextButton(onClick = { showInfo = true }) { Text(stringResource(R.string.about)) } }
        if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.primary) }
    }
    if (showGuides) AlertDialog(onDismissRequest = { showGuides = false }, title = { Text(stringResource(R.string.guides)) }, text = { Column(verticalArrangement = Arrangement.spacedBy(9.dp)) { Exercise.entries.forEach { Text(stringResource(R.string.guide_text, stringResource(it.titleRes), stringResource(it.cueRes))) } } }, confirmButton = { TextButton(onClick = { showGuides = false }) { Text(stringResource(R.string.close)) } })
    if (showInfo) AlertDialog(onDismissRequest = { showInfo = false }, title = { Text(stringResource(R.string.app_name)) }, text = { Text(stringResource(R.string.about_body)) }, confirmButton = { TextButton(onClick = { showInfo = false }) { Text(stringResource(R.string.close)) } })
    pendingImport?.let { uri -> AlertDialog(onDismissRequest = { pendingImport = null }, title = { Text(stringResource(R.string.import_replace_title)) }, text = { Text(stringResource(R.string.import_replace_body)) }, confirmButton = { TextButton(onClick = { vm.import(uri) { err -> message = err ?: importedMessage }; pendingImport = null }) { Text(stringResource(R.string.import_action)) } }, dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(stringResource(R.string.cancel)) } }) }
}

@Composable private fun IntroDialog(onDone: () -> Unit, onSkip: () -> Unit) {
    val pages = listOf(R.string.intro_training, R.string.intro_goal, R.string.intro_record, R.string.intro_life, R.string.intro_bar, R.string.intro_safety)
    var page by remember { mutableIntStateOf(0) }
    var dontShowAgain by remember { mutableStateOf(false) }
    val dismiss = { if (dontShowAgain) onDone() else onSkip() }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (page == 0) stringResource(R.string.intro_welcome) else stringResource(R.string.intro_count, page + 1, pages.size)) }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(stringResource(pages[page])); if (page == 0) Text(stringResource(R.string.encouragement), fontWeight = FontWeight.Bold); Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { dontShowAgain = !dontShowAgain }) { Checkbox(checked = dontShowAgain, onCheckedChange = { dontShowAgain = it }); Text(stringResource(R.string.intro_dont_show_again), style = MaterialTheme.typography.bodyMedium) } } }, confirmButton = { TextButton(onClick = { if (page == pages.lastIndex) onDone() else page++ }) { Text(if (page == pages.lastIndex) stringResource(R.string.intro_start) else stringResource(R.string.continue_label)) } }, dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.skip)) } })
}

private fun parseSpokenRepetitions(value: String): Int? {
    val direct = value.trim().toIntOrNull()
    if (direct != null) return direct.takeIf { it in 0..9_999_999 }
    val words = value.lowercase(java.util.Locale.GERMAN)
        .replace('ß', 's')
        .replace('ü', 'u').replace('ö', 'o').replace('ä', 'a')
        .replace(Regex("[^a-zäöü ]"), " ")
        .trim().split(Regex("\\s+")).filter { it.isNotBlank() && it !in setOf("wiederholung", "wiederholungen", "wdh") }
    if (words.isEmpty()) return null
    val small = mapOf("null" to 0L, "eins" to 1L, "ein" to 1L, "eine" to 1L, "zwei" to 2L, "drei" to 3L, "vier" to 4L, "fuenf" to 5L, "funf" to 5L, "sechs" to 6L, "sieben" to 7L, "acht" to 8L, "neun" to 9L, "zehn" to 10L, "elf" to 11L, "zwoelf" to 12L, "zwolf" to 12L, "dreizehn" to 13L, "vierzehn" to 14L, "fuenfzehn" to 15L, "funfzehn" to 15L, "sechzehn" to 16L, "siebzehn" to 17L, "achtzehn" to 18L, "neunzehn" to 19L)
    val tens = mapOf("zwanzig" to 20L, "dreissig" to 30L, "dreißig" to 30L, "vierzig" to 40L, "fuenfzig" to 50L, "funfzig" to 50L, "sechzig" to 60L, "siebzig" to 70L, "achtzig" to 80L, "neunzig" to 90L)
    fun tokenValue(token: String): Long? {
        small[token]?.let { return it }
        tens[token]?.let { return it }
        val parts = token.split("und", limit = 2)
        if (parts.size == 2) {
            val unit = small[parts[0]]
            val ten = tens[parts[1]]
            if (unit != null && ten != null) return unit + ten
        }
        return null
    }
    var total = 0L
    var current = 0L
    for (word in words) {
        val number = tokenValue(word)
        when {
            number != null -> current += number
            word == "hundert" -> current = (if (current == 0L) 1L else current) * 100L
            word == "tausend" -> { total += (if (current == 0L) 1L else current) * 1_000L; current = 0L }
            else -> return null
        }
    }
    return (total + current).takeIf { it in 0..9_999_999 }?.toInt()
}
