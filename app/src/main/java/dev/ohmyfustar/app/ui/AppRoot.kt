package dev.ohmyfustar.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.core.content.ContextCompat
import dev.ohmyfustar.app.data.Course
import dev.ohmyfustar.app.data.PERIOD_TIMES
import dev.ohmyfustar.app.data.Timetable
import dev.ohmyfustar.app.data.WEEKDAY_CN
import dev.ohmyfustar.app.data.timeRange
import dev.ohmyfustar.app.reminder.NextClassNotifier
import java.time.LocalDate

private val COURSE_COLORS = listOf(
    Color(0xFFD7E3FF),
    Color(0xFFFFDBCB),
    Color(0xFFD9E7CB),
    Color(0xFFF6D9EE),
    Color(0xFFFFEFC2),
    Color(0xFFCEE9E4),
)

/** Muted equivalents for dark mode; bright pastels glare on a black background. */
private val COURSE_COLORS_DARK = listOf(
    Color(0xFF2E3B57),
    Color(0xFF4A332A),
    Color(0xFF33422C),
    Color(0xFF46303F),
    Color(0xFF4A4125),
    Color(0xFF243F3B),
)

private fun colorFor(name: String, dark: Boolean): Color {
    val palette = if (dark) COURSE_COLORS_DARK else COURSE_COLORS
    return palette[(name.hashCode() and 0x7fffffff) % palette.size]
}

/** mm/dd~mm/dd of the displayed week, from the API's per-week date list. */
private fun weekDateRange(timetable: Timetable?): String? {
    val dates = timetable?.weekDates.orEmpty().filter { it.length >= 10 }
    if (dates.isEmpty()) return null
    fun fmt(iso: String) = "${iso.substring(5, 7)}/${iso.substring(8, 10)}"
    return "${fmt(dates.first())}~${fmt(dates.last())}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    vm: TimetableViewModel,
    initialUrl: String? = null,
    initialTab: String? = null,
) {
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) NextClassNotifier.update(context)
    }
    val state by vm.state.collectAsState()
    val maxJumpWeek = remember(state.timetable, state.currentWeek) {
        maxOf(
            20,
            state.currentWeek,
            state.timetable?.courses?.flatMap { it.weeks }?.maxOrNull() ?: 1,
        )
    }
    var tab by rememberSaveable { mutableStateOf(0) }
    var selectedDay by rememberSaveable { mutableStateOf(LocalDate.now().dayOfWeek.value) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showPaste by rememberSaveable { mutableStateOf(false) }
    var showJump by rememberSaveable { mutableStateOf(false) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(vm::importToken)
    }

    fun startScan() {
        scanLauncher.launch(
            ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt("扫描电脑上的 token 二维码")
                setBeepEnabled(false)
                setOrientationLocked(true)
            }
        )
    }

    LaunchedEffect(initialUrl) {
        initialUrl?.let(vm::importToken)
    }

    LaunchedEffect(initialTab) {
        if (initialTab == "today") tab = 1
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(if (state.token == null) "课表" else "第 ${state.week} 周")
                            if (state.token != null) {
                                weekDateRange(state.timetable)?.let { range ->
                                    Text(
                                        range,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                                    )
                                }
                            }
                        }
                        if (state.detected.isNotBlank()) {
                            Text(
                                state.detected,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (state.token != null) {
                        TextButton(onClick = {
                            selectedDay = LocalDate.now().dayOfWeek.value
                            tab = 1
                            if (state.week != state.currentWeek) vm.refresh()
                        }) { Text("今天") }
                        TextButton(onClick = { vm.refresh() }) { Text("刷新") }
                    }
                    TextButton(onClick = { showSettings = true }) { Text("设置") }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            if (state.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            state.error?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(message, Modifier.weight(1f), fontSize = 13.sp)
                        if (message.contains("token")) {
                            TextButton(onClick = { startScan() }) { Text("重新扫码") }
                        }
                    }
                }
            }

            if (state.token == null) {
                Onboarding(
                    onScan = { startScan() },
                    onPaste = { showPaste = true },
                )
            } else {
                WeekNav(
                    week = state.week,
                    currentWeek = state.currentWeek,
                    onPrev = { vm.loadWeek(state.week - 1) },
                    onNext = { vm.loadWeek(state.week + 1) },
                    onCurrent = { vm.refresh() },
                    onJump = { showJump = true },
                )
                TabRow(selectedTabIndex = tab) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = { Text("周视图") },
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = {
                            tab = 1
                            selectedDay = LocalDate.now().dayOfWeek.value
                        },
                        text = { Text("今日") },
                    )
                }
                val data = state.timetable
                when {
                    data == null -> Box(
                        Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("还没有数据，点右上角刷新", fontSize = 13.sp)
                    }
                    tab == 0 -> WeekGrid(
                        data,
                        state.week,
                        onDayClick = { day ->
                            selectedDay = day
                            tab = 1
                        },
                    )
                    else -> DayList(
                        timetable = data,
                        week = state.week,
                        day = selectedDay,
                        isToday = state.week == state.currentWeek &&
                            selectedDay == LocalDate.now().dayOfWeek.value,
                        onPrevDay = {
                            when {
                                selectedDay > 1 -> selectedDay -= 1
                                state.week > 1 -> {
                                    selectedDay = 7
                                    vm.loadWeek(state.week - 1)
                                }
                            }
                        },
                        onNextDay = {
                            when {
                                selectedDay < 7 -> selectedDay += 1
                                state.week < 30 -> {
                                    selectedDay = 1
                                    vm.loadWeek(state.week + 1)
                                }
                            }
                        },
                        onToday = {
                            selectedDay = LocalDate.now().dayOfWeek.value
                            if (state.week != state.currentWeek) vm.refresh()
                        },
                    )
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            state = state,
            onDismiss = { showSettings = false },
            onSave = { xnm, xqm, reminderEnabled, reminderFirst, reminderSecond ->
                if (reminderEnabled && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                vm.setSemester(xnm, xqm)
                vm.saveReminderSettings(reminderEnabled, reminderFirst, reminderSecond)
                showSettings = false
            },
            onScan = {
                showSettings = false
                startScan()
            },
            onPaste = {
                showSettings = false
                showPaste = true
            },
            onClear = {
                vm.clearToken()
                showSettings = false
            },
        )
    }

    if (showPaste) {
        PasteDialog(
            onDismiss = { showPaste = false },
            onSubmit = {
                vm.importToken(it)
                showPaste = false
            },
        )
    }

    if (showJump) {
        WeekJumpDialog(
            week = state.week,
            currentWeek = state.currentWeek,
            maxWeek = maxJumpWeek,
            onSelect = { vm.loadWeek(it) },
            onDismiss = { showJump = false },
        )
    }
}

@Composable
private fun Onboarding(onScan: () -> Unit, onPaste: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("导入课表", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Text(
            "在电脑上运行：\n" +
                ".venv-tools/bin/python tools/make_qr.py\n" +
                "然后用手机扫描屏幕上的二维码。",
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
            Text("扫码导入 token")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onPaste, modifier = Modifier.fillMaxWidth()) {
            Text("粘贴 URL")
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "token 只保存在本机；过期后重新扫码。",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun WeekNav(
    week: Int,
    currentWeek: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCurrent: () -> Unit,
    onJump: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onPrev) { Text("上一周") }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onJump) {
                    Text("第 $week 周 ▾")
                }
                if (week != currentWeek) {
                    TextButton(onClick = onCurrent) {
                        Text("本周", fontSize = 12.sp)
                    }
                }
            }
        }
        TextButton(onClick = onNext) { Text("下一周") }
    }
}

@Composable
private fun WeekGrid(timetable: Timetable, week: Int, onDayClick: (Int) -> Unit) {
    val cell = 64.dp
    val gap = 4.dp
    val row = cell + gap
    val totalHeight = row * 12
    val timeCol = 44.dp
    val todayIso = LocalDate.now().toString()
    val dark = isSystemInDarkTheme()
    val primary = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            Spacer(Modifier.width(timeCol))
            for (i in 1..7) {
                val isToday = timetable.weekDates.getOrNull(i - 1) == todayIso
                Column(
                    Modifier
                        .weight(1f)
                        .clickable { onDayClick(i) }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        WEEKDAY_CN[i],
                        fontSize = 12.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                        color = if (isToday) primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        timetable.weekDates.getOrNull(i - 1)?.takeLast(5) ?: "",
                        fontSize = 10.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                        color = if (isToday) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .width(timeCol)
                    .padding(start = 2.dp, end = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                for (p in 1..12) {
                    Box(Modifier.height(cell)) {
                        Text(
                            "$p",
                            modifier = Modifier.align(Alignment.Center),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            PERIOD_TIMES.getOrNull(p - 1)?.first ?: "",
                            modifier = Modifier.align(Alignment.TopCenter),
                            fontSize = 8.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                        Text(
                            PERIOD_TIMES.getOrNull(p - 1)?.second ?: "",
                            modifier = Modifier.align(Alignment.BottomCenter),
                            fontSize = 8.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                    if (p < 12) Spacer(Modifier.height(gap))
                }
            }
            for (day in 1..7) {
                val isToday = timetable.weekDates.getOrNull(day - 1) == todayIso
                Box(
                    Modifier
                        .weight(1f)
                        .height(totalHeight)
                        .then(
                            if (isToday) {
                                Modifier
                                    .background(
                                        primary.copy(alpha = 0.06f),
                                        RoundedCornerShape(8.dp),
                                    )
                                    .border(1.5.dp, primary, RoundedCornerShape(8.dp))
                            } else {
                                Modifier
                            }
                        )
                ) {
                    timetable.courses
                        .filter { it.weekday == day && week in it.weeks }
                        .forEach { course ->
                            val span = course.endPeriod - course.startPeriod + 1
                            Surface(
                                color = colorFor(course.name, dark),
                                shape = RoundedCornerShape(5.dp),
                                border = if (course.adjusted) {
                                    BorderStroke(2.dp, MaterialTheme.colorScheme.error)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .padding(1.dp)
                                    .offset(y = row * (course.startPeriod - 1))
                                    .height(cell * span + gap * (span - 1))
                                    .fillMaxWidth(),
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    Column(Modifier.padding(3.dp)) {
                                        Text(
                                            course.name,
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            course.room,
                                            fontSize = 9.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (course.adjustNote.contains("教室")) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    if (course.adjusted) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.error,
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp),
                                        ) {
                                            Text(
                                                "调",
                                                color = MaterialTheme.colorScheme.onError,
                                                fontSize = 8.sp,
                                                modifier = Modifier.padding(
                                                    horizontal = 3.dp,
                                                    vertical = 1.dp,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun DayList(
    timetable: Timetable,
    week: Int,
    day: Int,
    isToday: Boolean,
    onPrevDay: () -> Unit,
    onNextDay: () -> Unit,
    onToday: () -> Unit,
) {
    val courses = timetable.courses
        .filter { it.weekday == day && week in it.weeks }
        .sortedBy { it.startPeriod }
    val date = timetable.weekDates.getOrNull(day - 1)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onPrevDay) { Text("前一天") }
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    date ?: WEEKDAY_CN[day],
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "${WEEKDAY_CN[day]} · 第 $week 周",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onNextDay) { Text("后一天") }
        }
        if (!isToday) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(onClick = onToday) { Text("回到今天", fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (courses.isEmpty()) {
            Text("这一天没有课", fontSize = 15.sp)
        } else {
            courses.forEach { course ->
                CourseCard(course)
            }
        }
    }
}

@Composable
private fun CourseCard(course: Course) {
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                course.name,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
            )
            Text(
                "${timeRange(course)} · ${course.startPeriod}-${course.endPeriod} 节",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (course.adjusted) {
                Text(
                    "调课 · " + course.adjustNote,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (course.room.isNotBlank() || course.teacher.isNotBlank()) {
                val roomColor = if (course.adjustNote.contains("教室")) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                Text(
                    buildAnnotatedString {
                        if (course.room.isNotBlank()) {
                            withStyle(SpanStyle(color = roomColor)) { append(course.room) }
                        }
                        if (course.room.isNotBlank() && course.teacher.isNotBlank()) {
                            append(" · ")
                        }
                        if (course.teacher.isNotBlank()) append(course.teacher)
                    },
                    fontSize = 12.sp,
                )
            }
            Text(
                "周次: " + course.weeks.joinToString(","),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WeekJumpDialog(
    week: Int,
    currentWeek: Int,
    maxWeek: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转到周次") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (1..maxWeek).chunked(5).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { w ->
                            JumpChip(
                                label = "$w",
                                selected = w == week,
                                onClick = {
                                    onSelect(w)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(5 - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "点数字直接跳到该周；在周视图点日期可看那一天。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSelect(currentWeek)
                onDismiss()
            }) { Text("回到本周") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun JumpChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .padding(2.dp)
            .clickable(onClick = onClick),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 7.dp),
        )
    }
}

@Composable
private fun SettingsDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean, Int, Int) -> Unit,
    onScan: () -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
) {
    var xnm by remember { mutableStateOf(state.xnm) }
    var xqm by remember { mutableStateOf(state.xqm) }
    var reminderEnabled by remember { mutableStateOf(state.reminderEnabled) }
    var reminderFirst by remember { mutableStateOf(state.reminderFirst.toString()) }
    var reminderSecond by remember { mutableStateOf(state.reminderSecond.toString()) }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置") },
        text = {
            Column {
                Text(
                    "token: " + if (state.token == null) "未导入" else "已导入",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "当前学期: " + if (state.detected.isBlank()) "未识别" else state.detected,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = xnm,
                    onValueChange = { xnm = it },
                    label = { Text("学年 xnm（留空自动识别）") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = xqm,
                    onValueChange = { xqm = it },
                    label = { Text("学期 xqm（3/12/16，留空自动）") },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("课前提醒", fontWeight = FontWeight.Medium)
                        Text(
                            "默认 45 / 23 分钟，可修改",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = reminderEnabled,
                        onCheckedChange = { reminderEnabled = it },
                    )
                }
                Row {
                    OutlinedTextField(
                        value = reminderFirst,
                        onValueChange = { reminderFirst = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("提前 1（分）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = reminderSecond,
                        onValueChange = { reminderSecond = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("提前 2（分）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                Text(
                    "提醒需要通知权限；精确触发还需要「闹钟与提醒」权限。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (Build.VERSION.SDK_INT >= 31) {
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:${context.packageName}"),
                                )
                            )
                        }
                    }) { Text("精确提醒权限") }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(onClick = onScan) { Text("扫码") }
                    TextButton(onClick = onPaste) { Text("粘贴 URL") }
                    TextButton(onClick = onClear) { Text("清除 token") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val first = reminderFirst.toIntOrNull()?.coerceIn(1, 180)
                    ?: state.reminderFirst
                val second = reminderSecond.toIntOrNull()?.coerceIn(1, 180)
                    ?: state.reminderSecond
                onSave(xnm, xqm, reminderEnabled, first, second)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴换票 URL") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("https://org.app.fjnu.edu.cn/workbench/...") },
                minLines = 3,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(text) },
                enabled = text.isNotBlank(),
            ) { Text("导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}