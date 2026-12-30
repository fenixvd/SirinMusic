package ru.rainedev.sirinmusic

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import ru.rainedev.sirinmusic.ui.ColorPicker
import ru.rainedev.sirinmusic.ui.SettingsMenu
import ru.rainedev.sirinmusic.ui.SettingsPage
import ru.rainedev.sirinmusic.ui.settingsTransition
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.rainedev.sirinmusic.data.*
import ru.rainedev.sirinmusic.ui.theme.SirinMusicTheme

class SettingsActivity : ru.rainedev.sirinmusic.SirinActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SirinApp
        setContent {
            val appearance by app.settings.appearance.collectAsStateWithLifecycle()
            SirinMusicTheme(appearance) { SettingsScreen(app, appearance, onBack = ::finish) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(app: SirinApp, appearance: Appearance, onBack: () -> Unit) {
    val activity = checkNotNull(androidx.activity.compose.LocalActivity.current) as SettingsActivity
    var pageName by rememberSaveable { mutableStateOf<String?>(null) }
    var showMusicCache by rememberSaveable { mutableStateOf(false) }
    val page = pageName?.let { SettingsPage.valueOf(it) }
    var url by rememberSaveable { mutableStateOf(app.settings.baseUrl) }
    // Secret stays out of savedInstanceState and screenshots until explicitly revealed.
    var token by remember { mutableStateOf(app.settings.token) }
    var connectionSnapshot by remember { mutableStateOf(app.settings.snapshot()) }
    var reveal by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(app.settings) {
        val current = app.settings.snapshot()
        if (current != connectionSnapshot) {
            connectionSnapshot = current
            url = current.baseUrl
            token = current.token
            error = null
            reveal = false
        }
        onPauseOrDispose { }
    }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var clearing by remember { mutableStateOf(false) }
    var audioBytes by remember { mutableLongStateOf(0L) }
    var clearingAudio by remember { mutableStateOf(false) }
    var confirmUnlimitedCache by remember { mutableStateOf(false) }
    val cacheSettings by app.settings.cache.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    if (showMusicCache) {
        MusicCacheScreen(app) { showMusicCache = false }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 840.dp
    BackHandler(enabled = !wide && page != null) { pageName = null }
    val activePage = page ?: if (wide) SettingsPage.APPEARANCE else null
    LaunchedEffect(activePage) {
        if (activePage == SettingsPage.STORAGE) {
            cacheBytes = app.imageCache.diskBytes()
            audioBytes = app.audioCache.bytes()
        }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(if (wide) strings(R.string.main_activity_11) else page?.title ?: strings(R.string.main_activity_11)) }, navigationIcon = {
        IconButton(onClick = { if (!wide && page != null) pageName = null else onBack() }) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, strings(R.string.about_activity_2))
        }
    }) }, snackbarHost = { SnackbarHost(snack) }) { padding ->
        val density = LocalDensity.current
        AnimatedContent(
            targetState = activePage,
            modifier = Modifier.fillMaxSize().padding(padding),
            transitionSpec = {
                val from = initialState
                val to = targetState
                val forward = to != null && (from == null || to.ordinal >= from.ordinal)
                with(density) { settingsTransition(forward) }
            },
            label = "settings-page",
        ) { shownPage ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.widthIn(max = 1120.dp).fillMaxSize()) {
            if (wide || shownPage == null) {
                Column(Modifier.then(if (wide) Modifier.width(320.dp) else Modifier.weight(1f))
                    .verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(strings(R.string.settings_activity_1), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 16.dp))
                    SettingsMenu(shownPage, { pageName = it.name },
                        onAccount = { app.startActivity(android.content.Intent(app, AccountActivity::class.java)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) },
                        onServer = { app.startActivity(android.content.Intent(app, ServerSettingsActivity::class.java)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) },
                        onUpdates = app.updates::openSettings,
                        onAbout = { app.startActivity(android.content.Intent(app, AboutActivity::class.java)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) })
                }
            }
            if (shownPage != null) key(shownPage) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).imePadding().padding(24.dp)) {
            if (shownPage == SettingsPage.APPEARANCE) {
            Text(strings(R.string.language_title), style = MaterialTheme.typography.titleMedium)
            Text(strings(R.string.language_summary), style = MaterialTheme.typography.bodySmall)
            val language = AppLanguage.selection(activity)
            listOf("" to strings(R.string.settings_activity_4), "ru" to "Русский", "en" to "English").forEach { (code, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = language == code, onClick = { AppLanguage.set(activity, code) })
                    TextButton(onClick = { AppLanguage.set(activity, code) }) { Text(label) }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text(strings(R.string.settings_activity_2), style = MaterialTheme.typography.titleLarge)
            Text(strings(R.string.settings_activity_3), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
            ThemeMode.entries.forEach { mode ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(selected = appearance.theme == mode, onClick = { app.settings.setAppearance(appearance.copy(theme = mode)) })
                    TextButton(onClick = { app.settings.setAppearance(appearance.copy(theme = mode)) }) {
                        Text(when(mode) { ThemeMode.SYSTEM -> strings(R.string.settings_activity_4); ThemeMode.LIGHT -> strings(R.string.settings_activity_5); ThemeMode.DARK -> strings(R.string.settings_activity_6) })
                    }
                }
            }
            ListItem(headlineContent = { Text(strings(R.string.settings_activity_7)) }, supportingContent = {
                Text(if (Build.VERSION.SDK_INT >= 31) "Material You" else strings(R.string.settings_activity_8))
            }, trailingContent = { Switch(checked = appearance.dynamicColor && Build.VERSION.SDK_INT >= 31,
                enabled = Build.VERSION.SDK_INT >= 31, onCheckedChange = { app.settings.setAppearance(appearance.copy(dynamicColor = it)) }) })
            if (!appearance.dynamicColor || Build.VERSION.SDK_INT < 31) {
                Text(strings(R.string.settings_activity_9), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Palette.entries.forEach { palette ->
                        FilterChip(selected = appearance.palette == palette,
                            onClick = { app.settings.setAppearance(appearance.copy(palette = palette)) },
                            leadingIcon = { Box(Modifier.size(18.dp).background(
                                Color(if (palette == Palette.CUSTOM) appearance.customColor else palette.seed), CircleShape)) },
                            label = { Text(palette.label) })
                    }
                }
                if (appearance.palette == Palette.CUSTOM) ColorPicker(appearance.customColor) {
                    app.settings.setAppearance(appearance.copy(customColor = it))
                }
            }
            }
            if (shownPage == SettingsPage.APP) {
            ListItem(headlineContent = { Text(strings(R.string.settings_caching_1)) },
                supportingContent = { Text(strings(R.string.settings_caching_2)) },
                trailingContent = { Switch(checked = cacheSettings.cacheMusic,
                    onCheckedChange = { app.settings.setCacheSettings(cacheSettings.copy(cacheMusic = it)) }) })
            ListItem(headlineContent = { Text(strings(R.string.settings_caching_3)) },
                supportingContent = { Text(strings(R.string.settings_caching_4)) },
                trailingContent = { Switch(checked = cacheSettings.prefetchQueue, enabled = cacheSettings.cacheMusic,
                    onCheckedChange = { app.settings.setCacheSettings(cacheSettings.copy(prefetchQueue = it)) }) })
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text(strings(R.string.settings_caching_5), style = MaterialTheme.typography.titleMedium)
            ListItem(headlineContent = { Text(strings(R.string.settings_caching_unlimited)) },
                trailingContent = { Switch(checked = cacheSettings.limitBytes == 0L,
                    onCheckedChange = { enabled ->
                        if (enabled) confirmUnlimitedCache = true
                        else {
                            app.settings.setCacheSettings(cacheSettings.copy(limitBytes = CacheSettings.DEFAULT_LIMIT_BYTES))
                            scope.launch { app.audioCache.trimTo(CacheSettings.DEFAULT_LIMIT_BYTES) }
                        }
                    }) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                val sizeOptions = listOf(
                    100L * 1024 * 1024, CacheSettings.DEFAULT_LIMIT_BYTES,
                    500L * 1024 * 1024, 1024L * 1024 * 1024)
                sizeOptions.forEach { bytes ->
                    FilterChip(selected = cacheSettings.limitBytes == bytes,
                        onClick = {
                            app.settings.setCacheSettings(cacheSettings.copy(limitBytes = bytes))
                            scope.launch { app.audioCache.trimTo(bytes) }
                        },
                        label = { Text(android.text.format.Formatter.formatShortFileSize(app, bytes)) })
                }
            }
            var customLimit by rememberSaveable(cacheSettings.limitBytes) {
                mutableStateOf(cacheLimitGbText(cacheSettings.limitBytes))
            }
            var customLimitError by rememberSaveable { mutableStateOf(false) }
            fun applyCustomLimit() {
                val bytes = parseCacheLimitGb(customLimit)
                if (bytes == null) {
                    customLimitError = true
                } else {
                    customLimitError = false
                    app.settings.setCacheSettings(cacheSettings.copy(limitBytes = bytes))
                    scope.launch { app.audioCache.trimTo(bytes) }
                }
            }
            Text(strings(R.string.settings_caching_custom), style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 16.dp))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = customLimit,
                    onValueChange = { customLimit = it; customLimitError = false },
                    label = { Text(strings(R.string.settings_caching_custom_gb)) },
                    singleLine = true,
                    enabled = cacheSettings.limitBytes != 0L,
                    isError = customLimitError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = ::applyCustomLimit, enabled = cacheSettings.limitBytes != 0L) {
                    Text(strings(R.string.settings_caching_custom_apply))
                }
            }
            if (customLimitError) Text(strings(R.string.settings_caching_custom_invalid),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp))
            Text(strings(if (cacheSettings.limitBytes == 0L) R.string.settings_caching_unlimited_summary else R.string.settings_caching_6),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp))
            }
            if (shownPage == SettingsPage.STORAGE) {
            Text(strings(R.string.settings_activity_10), style = MaterialTheme.typography.titleLarge)
            Text(strings(R.string.settings_activity_11, android.text.format.Formatter.formatShortFileSize(app, cacheBytes)),
                Modifier.padding(top = 12.dp))
            Text(strings(R.string.settings_activity_12), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = !clearing, onClick = {
                clearing = true
                scope.launch {
                    try {
                        app.imageCache.clear()
                        cacheBytes = app.imageCache.diskBytes()
                        snack.showSnackbar(strings(R.string.settings_activity_13))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { snack.showSnackbar(strings(R.string.settings_activity_14)) }
                    finally { clearing = false }
                }
            }, modifier = Modifier.padding(top = 12.dp)) { Text(if (clearing) strings(R.string.settings_activity_15) else strings(R.string.settings_activity_16)) }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text(strings(R.string.settings_activity_25,
                android.text.format.Formatter.formatShortFileSize(app, audioBytes),
                if (cacheSettings.limitBytes == 0L) strings(R.string.settings_caching_unlimited)
                else android.text.format.Formatter.formatShortFileSize(app, cacheSettings.limitBytes)))
            Text(strings(R.string.settings_activity_27), style = MaterialTheme.typography.bodySmall)
            Button(enabled = !clearingAudio, onClick = { showMusicCache = true },
                modifier = Modifier.padding(top = 12.dp)) { Text(strings(R.string.music_cache_title)) }
            OutlinedButton(enabled = !clearingAudio, onClick = {
                clearingAudio = true
                scope.launch {
                    try {
                        app.audioCache.clear()
                        audioBytes = app.audioCache.bytes()
                        snack.showSnackbar(strings(R.string.settings_activity_29))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { snack.showSnackbar(strings(R.string.settings_activity_14)) }
                    finally { clearingAudio = false }
                }
            }, modifier = Modifier.padding(top = 12.dp)) { Text(if (clearingAudio) strings(R.string.settings_activity_15) else strings(R.string.settings_activity_28)) }

            }
            if (shownPage == SettingsPage.CONNECTION) {
            Text(strings(R.string.settings_activity_17), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(url, { url = it; error = null }, label = { Text(strings(R.string.server_settings_activity_10)) }, singleLine = true,
                enabled = !checking, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
            OutlinedTextField(token, { token = it; error = null }, label = { Text(strings(R.string.account_activity_33)) }, singleLine = true,
                enabled = !checking, visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), trailingIcon = {
                    IconButton(onClick = { reveal = !reveal }) { Icon(if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        if (reveal) strings(R.string.settings_activity_18) else strings(R.string.settings_activity_19)) }
                }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            Text(strings(R.string.settings_activity_20),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            Button(enabled = !checking, modifier = Modifier.fillMaxWidth().padding(top = 16.dp), onClick = {
                val validation = validateServerUrl(url) ?: if (token.isBlank()) strings(R.string.app_view_model_2) else null
                if (validation != null) error = validation else {
                    checking = true; error = null
                    scope.launch {
                        try {
                            val draft = ServerConnection(url.trim().trimEnd('/'), token.trim(), app.settings.clientId)
                            MusikApi(draft).validateConnection()
                            app.playback.stopDeviceControl()
                            app.playback.stop()
                            app.settings.switchConnection(draft.baseUrl, draft.token)
                            snack.showSnackbar(strings(R.string.settings_activity_21))
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.userMessage(R.string.settings_activity_22) }
                        finally { checking = false }
                    }
                }
            }) { Text(if (checking) strings(R.string.settings_activity_23) else strings(R.string.settings_activity_24)) }
            }
            }
            }
        }
        }
        }
    }
    if (confirmUnlimitedCache) AlertDialog(
        onDismissRequest = { confirmUnlimitedCache = false },
        title = { Text(strings(R.string.settings_caching_unlimited)) },
        text = { Text(strings(R.string.settings_caching_unlimited_warning)) },
        confirmButton = { TextButton(onClick = {
            app.settings.setCacheSettings(cacheSettings.copy(limitBytes = 0L))
            confirmUnlimitedCache = false
        }) { Text(strings(R.string.settings_caching_unlimited_enable)) } },
        dismissButton = { TextButton(onClick = { confirmUnlimitedCache = false }) { Text(strings(R.string.settings_caching_unlimited_cancel)) } },
    )
    }
}
