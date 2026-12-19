package app.luma.twofa

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.PersistableBundle
import android.view.TextureView
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

private fun nowSeconds() = Math.floorDiv(System.currentTimeMillis(), 1000L)

@Composable
internal fun AccountsScreen(model: AccountsModel, finish: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val hostView = LocalView.current
    var copying by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var deletion by remember { mutableStateOf<Pair<Account, Boolean>?>(null) }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = model.pendingImage
        model.pendingImage = null
        if (target != null && uri != null) model.photo(uri, target)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = model.pendingCamera
        model.pendingCamera = null
        if (target != null && granted) model.camera(target)
        else if (!granted) model.tell("Разрешите камеру в настройках или выберите QR из галереи")
    }
    val backupOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        model.finishExport(it)
    }
    val backupIn = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { model.openImport(it) }

    BackHandler {
        if (model.panel != Panel.NONE) model.dismiss() else if (!model.busy) finish()
    }
    LaunchedEffect(model.notice?.first) {
        model.notice?.second?.let {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it, duration = SnackbarDuration.Short)
        }
    }
    val isTemp = model.temporaryTab
    val list = if (isTemp) model.temporary else model.permanent
    val query = if (isTemp) "" else model.query.trim()
    val visible = remember(list, query) {
        list.filter { it.name.contains(query, ignoreCase = true) || it.label.contains(query, ignoreCase = true) }
            .sortedByDescending { it.pinned }
    }
    val clock = rememberOtpClock(owner.lifecycle, visible.isNotEmpty(), model.panel == Panel.NONE)
    fun copy(account: Account) {
        if (copying) return
        copying = true
        // Copy a snapshot of the key on the UI thread, not a mutable array that
        // can be erased by account deletion while generation is in progress.
        val snapshot = Account(account.name, account.label, account.key.copyOf(),
            account.algorithm, account.period, account.pinned, account.id)
        scope.launch {
            try {
                var interval: Long
                var value: String
                do {
                    interval = counter(nowSeconds(), snapshot.period)
                    value = withContext(Dispatchers.Default) { otp(snapshot, interval) }
                    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                    if ((model.permanent + model.temporary).none { it.id == account.id }) return@launch
                } while (interval != counter(nowSeconds(), snapshot.period))
                val clip = ClipData.newPlainText("Код подтверждения", value)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                hostView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                model.tell("Код скопирован")
            } finally {
                snapshot.key.fill(0)
                copying = false
            }
        }
    }
    if (model.panel == Panel.CAMERA) {
        Camera(model, model::dismiss)
    } else Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Box(Modifier.align(Alignment.TopCenter).widthIn(max = 610.dp).fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.cover_compact), contentDescription = null, modifier = Modifier.size(46.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(buildAnnotatedString {
                        append("Luma")
                        withStyle(SpanStyle(color = Quiet)) { append("2FA") }
                    }, Modifier.weight(1f).semantics { heading() }, color = Bright,
                        fontSize = 27.sp, lineHeight = 34.sp, letterSpacing = (-1.08).sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconAction("Меню", glyph = Glyph.SETTINGS, enabled = !model.busy, click = model::showBackup)
                }
                Tabs(isTemp) { model.temporaryTab = it }
                Spacer(Modifier.height(14.dp))
                if (isTemp) {
                    Row(Modifier.padding(horizontal = 5.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        LineIcon(R.drawable.ic_shield, Modifier.size(19.dp), Quiet)
                        Spacer(Modifier.width(10.dp))
                        Text("Временные аккаунты удаляются при закрытии приложения", color = Quiet,
                            fontSize = 13.sp, lineHeight = 19.sp)
                    }
                } else {
                    OutlinedTextField(model.query, { model.query = it.take(160) }, Modifier.fillMaxWidth(),
                        singleLine = true, placeholder = { Text("Поиск аккаунтов") },
                        leadingIcon = { LineIcon(R.drawable.ic_search, Modifier.size(20.dp), Quiet) },
                        trailingIcon = if (model.query.isBlank()) null else {
                            { IconAction("Очистить поиск", glyph = Glyph.CLEAR) { model.query = "" } }
                        },
                        shape = RoundedCornerShape(24.dp), colors = fieldColors())
                }
                Spacer(Modifier.height(15.dp))
                if (visible.isNotEmpty()) {
                    key(isTemp) {
                        LazyColumn(contentPadding = PaddingValues(bottom = 110.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(visible, key = { it.id }, contentType = { "account" }) { account ->
                                Card(account, clock, isTemp, { copy(account) },
                                    { model.edit(account, isTemp) }, { model.pin(account) },
                                    { deletion = account to isTemp })
                            }
                        }
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(bottom = 112.dp), contentAlignment = Alignment.Center) {
                        val availableHeight = maxHeight
                        val availableWidth = maxWidth
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (list.isEmpty() && query.isEmpty() && (isTemp || model.loaded) &&
                                availableHeight >= 210.dp && availableWidth >= 200.dp) {
                                Box(Modifier.fillMaxWidth().glass(Glass.CARD, 30.dp).clip(RoundedCornerShape(30.dp))
                                    .lumaAppear(), contentAlignment = Alignment.Center) {
                                    Image(painterResource(R.drawable.cover_shield), contentDescription = null,
                                        modifier = Modifier.fillMaxWidth().height((availableHeight - 65.dp).coerceIn(100.dp, 160.dp)))
                                }
                            } else {
                                LineIcon(R.drawable.ic_shield, Modifier.size(38.dp), Muted)
                            }
                            Spacer(Modifier.height(13.dp))
                            val message = when {
                                !isTemp && model.failed -> "Хранилище недоступно"
                                !isTemp && !model.loaded -> "Открываем хранилище…"
                                query.isNotEmpty() -> "Аккаунты не найдены"
                                isTemp -> "Нет временных аккаунтов"
                                else -> "Нет постоянных аккаунтов"
                            }
                            Text(message, color = Quiet, textAlign = TextAlign.Center)
                            if (!isTemp && model.failed) TextButton(onClick = model::load) { Text("Повторить") }
                        }
                    }
                }
            }
            Column(Modifier.align(Alignment.BottomEnd).padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.End) {
                SnackbarHost(snackbar) { data ->
                    Snackbar(data, modifier = Modifier.padding(bottom = 10.dp), shape = RoundedCornerShape(16.dp),
                        containerColor = Color(0xff202020), contentColor = Bright)
                }
                GlassButton("Добавить", model::showAdd, style = Glass.FLOATING,
                    enabled = !model.busy && (model.loaded || isTemp), leading = { Symbol(Glyph.PLUS, 20.dp) })
            }
        }
    }
    deletion?.let { (account, temporary) ->
        AlertDialog(
            onDismissRequest = { deletion = null },
            modifier = Modifier.glass(Glass.PANEL, 28.dp),
            shape = RoundedCornerShape(28.dp),
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            title = { Text("Удалить аккаунт?", color = Bright, fontWeight = FontWeight.Medium) },
            text = { Text(if (temporary) account.name else account.name + "\n\nУбедитесь, что у вас есть резервная копия или другой способ входа.", color = Quiet) },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            confirmButton = { DeleteDialogAction("Удалить", destructive = true) { deletion = null; model.remove(account, temporary) } },
            dismissButton = { DeleteDialogAction("Отмена") { deletion = null } }
        )
    }

    val requested = model.panel.takeUnless { it == Panel.NONE || it == Panel.CAMERA }
    SecureSheet(requested, model.busy, model::dismiss) { shown, closing ->
        // The outgoing sheet stays on screen until it has fully slid away.
        val controls = !model.busy && !closing
        val form = remember(shown) { model.draft }
        val count = remember(shown) { model.preview?.additions?.size ?: 0 }
        val duplicates = remember(shown) { model.preview?.duplicates ?: 0 }
        when (shown) {
            Panel.ADD -> {
                SheetTitle("Добавить аккаунт")
                Text(if (model.source()) "Во временные" else "В постоянные", color = Quiet, fontSize = 14.sp)
                ActionRow("Сканировать QR", R.drawable.ic_camera, controls) {
                    val target = model.source()
                    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                        model.camera(target)
                    else {
                        model.pendingCamera = target
                        permission.launch(Manifest.permission.CAMERA)
                    }
                }
                ActionRow("QR из галереи", R.drawable.ic_image, controls) {
                    model.pendingImage = model.source()
                    model.dismiss()
                    if (runCatching { photo.launch("image/*") }.isFailure) {
                        model.pendingImage = null
                        model.tell("Галерея недоступна на этом устройстве")
                    }
                }
                ActionRow("Ввести ключ", R.drawable.ic_shield, controls, click = model::manual)
                CancelButton(controls, model::dismiss)
            }
            Panel.FORM -> form?.let { AccountForm(model, it, controls) }
            Panel.BACKUP -> {
                SheetTitle("Резервная копия")
                val canExport = model.loaded && model.permanent.isNotEmpty()
                ActionRow("Экспорт", R.drawable.ic_export, controls && canExport && !model.pickingImport, subtitle = when {
                    model.failed -> "Хранилище недоступно"
                    !model.loaded -> "Открываем хранилище…"
                    !canExport -> "Нет аккаунтов для экспорта"
                    else -> "Сохранить постоянные аккаунты в файл"
                }, styled = true, click = model::beginExport)
                ActionRow("Импорт", R.drawable.ic_import, controls && model.loaded && !model.pickingImport,
                    subtitle = "Восстановить аккаунты из файла", styled = true) {
                    if (model.prepareImport() &&
                        runCatching { backupIn.launch(arrayOf("*/*")) }.isFailure) model.pickerFailed()
                }
                InlineMessage(model.message)
                CancelButton(controls, model::dismiss)
            }
            Panel.EXPORT -> PasswordForm(model, true, controls) { password, confirm ->
                if (model.prepareExport(password, confirm)) {
                    if (runCatching { backupOut.launch("Luma2FA.luma2fa") }.isFailure) {
                        model.finishExport(null)
                        model.pickerFailed()
                    }
                }
            }
            Panel.EXPORT_PROGRESS -> {
                SheetTitle("Экспорт аккаунтов")
                if (model.busy) OperationStatus("Шифруем копию…")
                else if (model.message.isBlank()) Text("Выберите, куда сохранить файл", color = Quiet)
                InlineMessage(model.message)
                if (model.message.isNotBlank()) CancelButton(controls, model::showBackup)
            }
            Panel.IMPORT -> PasswordForm(model, false, controls) { password, _ -> model.readImport(password) }
            Panel.PREVIEW -> {
                SheetTitle("Импорт аккаунтов")
                Column(Modifier.fillMaxWidth().glass(Glass.CARD, 17.dp).padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Добавить · $count", color = Bright, fontWeight = FontWeight.SemiBold)
                    Text("Уже есть в списке или повторяются в файле · $duplicates", color = Quiet)
                }
                if (model.busy) OperationStatus("Сохраняем аккаунты…")
                InlineMessage(model.message)
                GlassButton(if (count == 0) "Готово" else "Добавить аккаунты",
                    model::confirmImport, Modifier.fillMaxWidth(), Glass.PRIMARY, controls)
                if (count > 0) CancelButton(controls, model::dismiss)
            }
            Panel.NONE, Panel.CAMERA -> Unit
        }
    }
}

@Composable
private fun Tabs(temporary: Boolean, change: (Boolean) -> Unit) {
    val x by animateFloatAsState(if (temporary) 1f else 0f, tween(220, easing = LumaCurve), label = "tab")
    Box(Modifier.fillMaxWidth().glass(Glass.TRACK, 26.dp)) {
        Box(Modifier.matchParentSize().padding(1.dp)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(.5f)
                .graphicsLayer { translationX = size.width * x }.glass(Glass.SELECTED, 25.dp))
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            listOf(false to "Постоянные", true to "Временные").forEach { (tab, text) ->
                Box(Modifier.weight(1f).lumaAction({ change(tab) }, 25.dp, selectedTab = tab == temporary)
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center) {
                    Text(text, color = lerp(Quiet, Bright, if (tab) x else 1f - x), fontSize = 14.sp,
                        textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun Card(account: Account, clock: OtpClock, temporary: Boolean, copy: () -> Unit,
                 edit: () -> Unit, pin: () -> Unit, remove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val widthPx = LocalWindowInfo.current.containerSize.width
    val width = with(density) { widthPx.toDp() }
    val big = density.fontScale > 1.25f || width < 345.dp
    Column(Modifier.fillMaxWidth().glass(Glass.CARD, 22.dp).padding(start = 16.dp, end = 8.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LineIcon(if (account.pinned) R.drawable.ic_pin else R.drawable.ic_shield,
                Modifier.size(20.dp).then(if (account.pinned) Modifier.semantics { contentDescription = "Закреплено" } else Modifier),
                if (account.pinned) Bright else Quiet)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = 11.dp)) {
                Text(account.name, color = Bright, fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (account.label.isNotBlank()) Text(account.label, color = Quiet, fontSize = 13.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box {
                IconAction("Действия с аккаунтом", glyph = Glyph.MORE) { menu = true }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                    modifier = Modifier.widthIn(min = 216.dp, max = 280.dp).glass(Glass.PANEL, 22.dp),
                    shape = RoundedCornerShape(22.dp),
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    properties = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.SecureOn)
                ) {
                    AccountMenuAction("Переименовать", Glyph.EDIT) { menu = false; edit() }
                    if (!temporary) {
                        AccountMenuDivider()
                        AccountMenuAction(if (account.pinned) "Открепить" else "Закрепить", Glyph.PIN) {
                            menu = false; pin()
                        }
                    }
                    AccountMenuDivider()
                    AccountMenuAction("Удалить", Glyph.TRASH, destructive = true) { menu = false; remove() }
                }
            }
        }
        if (big) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Code(account, clock.seconds, Modifier.weight(1f), 27)
                IconAction("Копировать код", icon = R.drawable.ic_copy, click = copy)
            }
            Countdown(account.period, clock, Modifier.padding(top = 3.dp))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Code(account, clock.seconds, Modifier.weight(1f), 30)
                IconAction("Копировать код", icon = R.drawable.ic_copy, click = copy)
                Box(Modifier.height(27.dp).width(1.dp).background(Cut))
                Countdown(account.period, clock, Modifier.padding(start = 11.dp, end = 6.dp))
            }
        }
    }
}

/** Reuse the same glass and press feedback as the rest of the app.
 * DropdownMenu retains viewport-aware placement, focus, dismissal and scrolling. */
@Composable
private fun AccountMenuAction(label: String, glyph: Glyph, destructive: Boolean = false, click: () -> Unit) {
    val color = if (destructive) Red else Bright
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)
            .lumaAction(click, radius = 14.dp, style = Glass.BUTTON)
            .heightIn(min = 48.dp).padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Symbol(glyph, 20.dp, color)
        Spacer(Modifier.width(11.dp))
        Text(label, color = color, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun AccountMenuDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 18.dp, vertical = 3.dp), color = Cut, thickness = .65.dp)
}

@Composable
private fun DeleteDialogAction(label: String, destructive: Boolean = false, click: () -> Unit) {
    Box(Modifier.lumaAction(click, radius = 30.dp, style = if (destructive) Glass.PRIMARY else Glass.BUTTON)
        .heightIn(min = 48.dp).padding(horizontal = 15.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (destructive) Red else Bright, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Code(account: Account, clock: State<Long>, modifier: Modifier, font: Int) {
    val current by remember(account, clock) { derivedStateOf { counter(clock.value, account.period) } }
    val interval = current
    val result = key(account.id, interval) {
        val generated by produceState<String?>(null, account.id, interval) {
            val snapshot = Account(account.name, account.label, account.key.copyOf(),
                account.algorithm, account.period, account.pinned, account.id)
            try {
                value = withContext(Dispatchers.Default) { otp(snapshot, interval) }
            } finally { snapshot.key.fill(0) }
        }
        generated
    }
    val value = result
    Text(value?.let { it.take(3) + " " + it.takeLast(3) } ?: "··· ···", modifier = modifier,
        color = Bright, fontFamily = FontFamily.Monospace, fontSize = font.sp, maxLines = 1,
        lineHeight = (font + 7).sp, overflow = TextOverflow.Ellipsis,
        fontWeight = FontWeight.Medium, letterSpacing = .5.sp)
}

private class OtpClock {
    val seconds = mutableLongStateOf(nowSeconds())
    val frameMillis = mutableLongStateOf(System.currentTimeMillis())
}

@Composable
private fun rememberOtpClock(lifecycle: Lifecycle, hasAccounts: Boolean, smooth: Boolean): OtpClock {
    val clock = remember { OtpClock() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val millis = System.currentTimeMillis()
                clock.seconds.longValue = Math.floorDiv(millis, 1000L)
                clock.frameMillis.longValue = millis
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lifecycle, hasAccounts, smooth) {
        if (!hasAccounts) return@LaunchedEffect
        val duration = coroutineContext[MotionDurationScale]
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val millis = System.currentTimeMillis()
                clock.seconds.longValue = Math.floorDiv(millis, 1000L)
                clock.frameMillis.longValue = millis
                // The countdown tracks wall time. The animation setting only controls interpolation.
                val untilSecond = 1000L - Math.floorMod(millis, 1000L)
                // One 20 Hz drawing tick at most, always aligned to second boundaries.
                // No work on the GPU/CPU at display refresh rate.
                delay(if (smooth && duration?.scaleFactor != 0f) minOf(50L, untilSecond) else untilSecond)
            }
        }
    }
    return clock
}

@Composable
private fun Countdown(period: Int, clock: OtpClock, modifier: Modifier) {
    val left = remaining(clock.seconds.longValue, period)
    val color = if (left <= minOf(5, (period / 5).coerceAtLeast(1))) Amber else Bright
    val numberWidth = with(LocalDensity.current) { (period.toString().length * 8).sp.toDp() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(20.dp)) {
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            val duration = period * 1000L
            val fraction = (duration - Math.floorMod(clock.frameMillis.longValue, duration)).toFloat() / duration
            drawCircle(Color(0xff303030), style = stroke)
            drawArc(color, -90f, 360f * fraction, false, style = stroke)
        }
        Spacer(Modifier.width(7.dp))
        Text(left.toString(), modifier = Modifier.widthIn(min = numberWidth), color = color, fontSize = 13.sp,
            fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, softWrap = false)
        Text(" с", color = color, fontSize = 13.sp, softWrap = false)
    }
}

@Composable
internal fun LineIcon(id: Int, modifier: Modifier, color: Color = Bright) {
    Icon(painterResource(id), contentDescription = null, modifier = modifier, tint = color)
}

@Composable
internal fun IconAction(label: String, icon: Int? = null, glyph: Glyph? = null, enabled: Boolean = true, click: () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = label }.lumaAction(click, radius = 23.dp, style = if (label == "Меню") Glass.BUTTON else null, enabled = enabled, clickLabel = label),
        contentAlignment = Alignment.Center) {
        icon?.let { LineIcon(it, Modifier.size(22.dp)) }
        glyph?.let { Symbol(it, 21.dp) }
    }
}

@Composable
private fun ActionRow(label: String, icon: Int, enabled: Boolean, subtitle: String? = null,
                      styled: Boolean = false, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().lumaAction(click, style = if (styled) Glass.CARD else null, enabled = enabled)
        .heightIn(min = 54.dp).padding(horizontal = if (styled) 14.dp else 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        LineIcon(icon, Modifier.size(23.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, color = Bright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            subtitle?.let { Text(it, color = Quiet, fontSize = 13.sp, lineHeight = 18.sp) }
        }
        Spacer(Modifier.width(8.dp))
        Symbol(Glyph.ARROW, 17.dp, Quiet)
    }
    if (!styled) HorizontalDivider(color = Cut)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecureSheet(requested: Panel?, busy: Boolean, dismiss: () -> Unit,
                        body: @Composable ColumnScope.(Panel, Boolean) -> Unit) {
    var shown by remember { mutableStateOf(requested) }
    val canHide by rememberUpdatedState(!busy || requested == null)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canHide })
    LaunchedEffect(requested) {
        if (requested == null) {
            if (shown != null) {
                focus.clearFocus()
                keyboard?.hide()
                sheet.hide()
                shown = null
            }
        } else {
            if (shown != requested && shown != null) {
                focus.clearFocus()
                keyboard?.hide()
                if (sheet.targetValue == SheetValue.Hidden) sheet.show()
            }
            shown = requested
        }
    }
    val current = shown ?: return
    val config = LocalConfiguration.current
    val night = remember(config) { Configuration(config).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    } }
    CompositionLocalProvider(LocalConfiguration provides night) {
        ModalBottomSheet(onDismissRequest = { if (requested == current) dismiss() },
            sheetState = sheet, dragHandle = null,
            containerColor = Color.Transparent, contentColor = Bright, scrimColor = Color.Black.copy(alpha = .64f),
            tonalElevation = 0.dp, shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn,
                shouldDismissOnBackPress = !busy),
            contentWindowInsets = { WindowInsets.safeDrawing }) {
            key(current) {
                Column(Modifier.fillMaxWidth().glass(Glass.PANEL, 30.dp, topOnly = true)
                    .imePadding().verticalScroll(rememberScrollState()).padding(start = 19.dp, end = 19.dp, top = 10.dp, bottom = 21.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).size(40.dp, 5.dp)
                        .background(Muted, RoundedCornerShape(8.dp)))
                    body(current, requested != current)
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, fontSize = 25.sp, lineHeight = 31.sp, color = Bright,
        fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun CancelButton(enabled: Boolean, click: () -> Unit) {
    GlassButton("Отмена", click, Modifier.fillMaxWidth(), enabled = enabled)
}

@Composable
private fun OperationStatus(text: String) {
    Text(text, color = Bright, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Bright, trackColor = Color(0xff202020))
}

@Composable
private fun AccountForm(model: AccountsModel, draft: Draft, enabled: Boolean) {
    SheetTitle(if (draft.original == null) "Добавить аккаунт" else "Переименовать")
    Text(if (draft.temporary) "Временный аккаунт" else "Постоянный аккаунт", color = Quiet)
    ValueField("Название аккаунта", draft.name, 160, enabled) { draft.name = it }
    ValueField("Подпись (необязательно)", draft.label, 160, enabled) { draft.label = it }
    if (draft.qr == null && draft.original == null) {
        SecretField("Секретный ключ Base32", draft.secret, 1024, enabled) { draft.secret = it }
    }
    draft.qr?.let { Text("Код из 6 цифр · ${it.algorithm.name} · ${it.period} с", color = Quiet, fontSize = 14.sp) }
    InlineMessage(model.message)
    GlassButton(if (model.busy) "Сохранение…" else "Сохранить",
        model::save, Modifier.fillMaxWidth(), Glass.PRIMARY, enabled)
}

@Composable
private fun PasswordForm(model: AccountsModel, export: Boolean, enabled: Boolean, submit: (String, String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SheetTitle(if (export) "Экспорт аккаунтов" else "Пароль резервной копии")
    if (export) Text("Файл содержит только постоянные аккаунты. Пароль понадобится для импорта.", color = Quiet)
    SecretField("Пароль", password, 256, enabled) { password = it }
    if (export) SecretField("Повторите пароль", confirmation, 256, enabled) { confirmation = it }
    if (model.busy) OperationStatus("Проверяем файл…")
    InlineMessage(model.message)
    GlassButton(if (export) "Выбрать файл" else "Проверить файл", {
        focus.clearFocus()
        keyboard?.hide()
        submit(password, confirmation)
    }, Modifier.fillMaxWidth(), Glass.PRIMARY, enabled)
    CancelButton(enabled, model::showBackup)
}

@Composable
private fun InlineMessage(message: String) {
    if (message.isNotBlank()) Text(message, color = Red, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Color(0xff141414), unfocusedContainerColor = Color(0xff0d0d0d),
    unfocusedBorderColor = Color(0x22FFFFFF), focusedBorderColor = Quiet
)

@Composable
private fun ValueField(label: String, value: String, max: Int, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.take(max)) }, Modifier.fillMaxWidth(), singleLine = true, enabled = enabled,
        label = { Text(label) }, shape = RoundedCornerShape(15.dp), colors = fieldColors())
}

@Composable
private fun SecretField(label: String, value: String, max: Int, enabled: Boolean, change: (String) -> Unit) {
    var revealed by remember { mutableStateOf(false) }
    OutlinedTextField(value, { change(it.take(max)) }, Modifier.fillMaxWidth(), singleLine = true, enabled = enabled,
        label = { Text(label) }, shape = RoundedCornerShape(15.dp), colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { IconAction(if (revealed) "Скрыть" else "Показать", icon = R.drawable.ic_eye, enabled = enabled) { revealed = !revealed } })
}

@Composable
private fun Camera(model: AccountsModel, close: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateAsState()
    val view = remember { TextureView(context) }
    val target = model.source()
    var error by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    DisposableEffect(view, resumed) {
        val camera = if (resumed) {
            ready = false
            Lens(context, view, ScanGate(), true, object : Lens.Events {
                override fun ready(flash: Boolean, maxZoom: Float) = Unit
                override fun firstFrame() { ready = true }
                override fun found(text: String) { if (model.panel == Panel.CAMERA && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) model.qr(text, target) }
                override fun error(description: String) { error = description }
            })
        } else null
        onDispose { camera?.close() }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .76f)).padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconAction("Назад", glyph = Glyph.BACK, click = close)
            Text("Сканировать QR", color = Bright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Canvas(Modifier.align(Alignment.Center).size(235.dp)) {
            val a = 1.dp.toPx()
            val b = size.width - a
            val l = 22.dp.toPx()
            for ((x, dx) in listOf(a to l, b to -l)) for ((y, dy) in listOf(a to l, b to -l)) {
                drawLine(Bright, Offset(x, y), Offset(x + dx, y), 2.dp.toPx(), StrokeCap.Round)
                drawLine(Bright, Offset(x, y), Offset(x, y + dy), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(error.ifBlank { if (ready) "Наведите камеру на QR-код TOTP" else "Открываем камеру…" },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .76f))
                .padding(22.dp), color = Bright, textAlign = TextAlign.Center)
    }
}
