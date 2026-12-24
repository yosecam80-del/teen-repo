package dev.bosz.localfm

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

data class ExternalOpenRequest(
    val uri: Uri,
    val mimeType: String?,
    val displayName: String,
    val token: Long
)

class MainActivity : ComponentActivity() {

    companion object {
        private val uiVisible = java.util.concurrent.atomic.AtomicBoolean(false)
        private const val TERMUX_PROBE_RESULT_ACTION = "dev.bosz.localfm.TERMUX_PROBE_RESULT"
        // Termux sends the outer result Bundle under "result".
        // Keys inside that Bundle are the actual constant values below.
        private const val TERMUX_RESULT_BUNDLE_KEY = "result"
        private const val TERMUX_RESULT_EXIT_CODE = "exitCode"
        private const val TERMUX_RESULT_ERR = "err"
        private const val TERMUX_RESULT_ERRMSG = "errmsg"
        fun isUiVisibleNow(): Boolean = uiVisible.get()
    }

    private val hasStoragePerm = mutableStateOf(false)
    private val termuxRunPermission = mutableStateOf(false)
    private val termuxProbeStatus = mutableStateOf("UNKNOWN")
    private val storageInfo = mutableStateOf<StorageReadState>(StorageReadState.Unavailable("Chưa đo dung lượng"))
    private val isInPipMode = mutableStateOf(false)
    private val termuxTreeUri = mutableStateOf<Uri?>(null)
    private val externalOpen = mutableStateOf<ExternalOpenRequest?>(null)
    private val bgUnloadHandler = Handler(Looper.getMainLooper())
    private val bgUnloadRunnable = Runnable {
        if (!uiVisible.get() && !AiIndexService.isRunningNow() && !isInPipMode.value) {
            Siglip2Engine.unloadIfIdle(minIdleMs = 0L)
            WhisperAsrEngine.unloadIfIdle(minIdleMs = 0L)
        }
    }

    private val pickTermuxTree = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            saveTermuxTreeUri(uri)
            termuxTreeUri.value = uri
        }
    }

    private val requestTermuxRunPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        termuxRunPermission.value = granted
        if (!granted) termuxProbeStatus.value = "UNKNOWN"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AiModelHub.init(applicationContext)
        FmTheme.init(applicationContext)
        termuxTreeUri.value = loadTermuxTreeUri()
        refreshState()
        handleIncomingIntent(intent)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContent {
            val activePal = FmTheme.c
            @Suppress("DEPRECATION")
            run {
                val barHex = if (activePal.isObsidian) "#040406" else "#090B10"
                window.statusBarColor = AndroidColor.parseColor(barHex)
                window.navigationBarColor = AndroidColor.parseColor(barHex)
            }
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = activePal.accent,
                    background = activePal.bg,
                    surface = activePal.surface,
                    surfaceVariant = activePal.surfaceAlt,
                    onPrimary = activePal.bg,
                    onBackground = activePal.textMain,
                    onSurface = activePal.textMain
                )
            ) {
                CompositionLocalProvider(
                    LocalPipController provides PipController(
                        isInPip = isInPipMode.value,
                        enterPip = { enterVideoPip() }
                    ),
                    LocalTermuxSaf provides TermuxSafController(
                        treeUri = termuxTreeUri.value,
                        requestConnect = { launchTermuxPicker() },
                        disconnect = { clearTermuxTreeUri() }
                    )
                ) {
                    LocalFmApp(
                        hasStoragePerm = hasStoragePerm.value,
                        storage = storageInfo.value,
                        onRequestPermission = { requestStorageAccess() },
                        onRefreshStorage = { refreshState() },
                        externalOpen = externalOpen.value,
                        onConsumeExternalOpen = { externalOpen.value = null },
                        onOpenDefaultAppSettings = { openDefaultAppSettings() },
                        termuxRunPermissionGranted = termuxRunPermission.value,
                        termuxProbeStatus = termuxProbeStatus.value,
                        onRequestTermuxRunPermission = {
                            requestTermuxRunPermission.launch("com.termux.permission.RUN_COMMAND")
                        },
                        onProbeTermuxRunCommand = { requestTermuxProbe() },
                        onOpenTermuxSettings = { openTermuxAppSettings() },
                        onOpenTermuxApp = { openTermuxApp() },
                        onOpenLocalAppSettings = { openLocalAppSettings() },
                        onRefreshPermissions = { refreshState() }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == TERMUX_PROBE_RESULT_ACTION) {
            val result = intent.getBundleExtra(TERMUX_RESULT_BUNDLE_KEY)
            val message = result?.getString(TERMUX_RESULT_ERRMSG)
            val exitCode = result?.getInt(TERMUX_RESULT_EXIT_CODE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            val errCode = result?.getInt(TERMUX_RESULT_ERR, android.app.Activity.RESULT_OK)
                ?: android.app.Activity.RESULT_OK
            termuxProbeStatus.value = when {
                !message.isNullOrBlank() -> "BLOCKED: $message"
                errCode != android.app.Activity.RESULT_OK -> "BLOCKED: Termux từ chối RUN_COMMAND (err=$errCode)"
                exitCode == 0 -> "PASS"
                exitCode != Int.MIN_VALUE -> "FAILED: lệnh kiểm tra trả exit=$exitCode"
                else -> "UNKNOWN: kết quả Termux không đầy đủ"
            }
            return
        }
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        uiVisible.set(true)
        bgUnloadHandler.removeCallbacks(bgUnloadRunnable)
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    override fun onStop() {
        super.onStop()
        uiVisible.set(false)
        if (!isChangingConfigurations && !isInPipMode.value) {
            bgUnloadHandler.removeCallbacks(bgUnloadRunnable)
            bgUnloadHandler.postDelayed(bgUnloadRunnable, 4_000L)
        }
    }

    override fun onDestroy() {
        uiVisible.set(false)
        bgUnloadHandler.removeCallbacks(bgUnloadRunnable)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            VideoThumbCache.trimMemory()
            if (!AiIndexService.isRunningNow() && !isInPipMode.value) {
                bgUnloadHandler.removeCallbacks(bgUnloadRunnable)
                Siglip2Engine.unloadIfIdle(minIdleMs = 0L)
                WhisperAsrEngine.unloadIfIdle(minIdleMs = 0L)
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val act = intent.action
        if (act != Intent.ACTION_VIEW && act != Intent.ACTION_EDIT) return
        val uri = intent.data ?: return
        val mime = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
        val name = resolveDisplayName(uri)
        externalOpen.value = ExternalOpenRequest(
            uri = uri,
            mimeType = mime,
            displayName = name,
            token = System.nanoTime()
        )
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return java.io.File(uri.path ?: "").name.ifEmpty { "tep_ngoai" }
        }
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val n = c.getString(idx)
                        if (!n.isNullOrBlank()) return n
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "tep_ngoai"
    }

    private fun openDefaultAppSettings() {
        val pkgUri = Uri.parse("package:$packageName")
        val opened = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, pkgUri))
            }.isSuccess
        } else {
            false
        }
        if (!opened) {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode.value = isInPictureInPictureMode
    }

    private fun enterVideoPip() {
        runCatching {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    private fun launchTermuxPicker() {
        runCatching {
            val hint = Uri.parse("content://com.termux.documents/tree/%2Fdata%2Fdata%2Fcom.termux%2Ffiles%2Fhome")
            pickTermuxTree.launch(hint)
        }.onFailure {
            runCatching { pickTermuxTree.launch(null) }
        }
    }

    private fun prefs() = getSharedPreferences("localfm_prefs", Context.MODE_PRIVATE)

    private fun saveTermuxTreeUri(uri: Uri) {
        prefs().edit().putString("termux_tree_uri", uri.toString()).apply()
    }

    private fun clearTermuxTreeUri() {
        prefs().edit().remove("termux_tree_uri").apply()
        termuxTreeUri.value = null
    }

    private fun loadTermuxTreeUri(): Uri? {
        val raw = prefs().getString("termux_tree_uri", null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val granted = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (granted) uri else null
    }

    private fun requestTermuxProbe() {
        if (!DeepBridgeClient.hasTermuxRunPermission(this)) {
            termuxProbeStatus.value = "BLOCKED: Chưa cấp RUN_COMMAND"
            return
        }
        termuxProbeStatus.value = "PENDING"
        runCatching {
            val callback = Intent(this, MainActivity::class.java).apply {
                action = TERMUX_PROBE_RESULT_ACTION
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pendingFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                    android.app.PendingIntent.FLAG_MUTABLE else 0)
            val callbackPendingIntent = android.app.PendingIntent.getActivity(
                this, System.nanoTime().toInt(), callback, pendingFlags
            )
            val command = Intent("com.termux.RUN_COMMAND").apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", "printf LOCALFM_RUN_COMMAND_OK"))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
                putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Local FM permission probe")
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callbackPendingIntent)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(command)
            else startService(command)
        }.onFailure {
            termuxProbeStatus.value = "FAILED: ${it.message ?: it.javaClass.simpleName}"
        }
    }

    private fun openTermuxAppSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:com.termux")))
        }
    }

    private fun openTermuxApp() {
        val launch = packageManager.getLaunchIntentForPackage("com.termux")
        if (launch != null) startActivity(launch) else openTermuxAppSettings()
    }

    private fun openLocalAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun refreshState() {
        val storagePermission = checkStoragePermission()
        hasStoragePerm.value = storagePermission
        termuxTreeUri.value = loadTermuxTreeUri()
        val runPermissionGranted = DeepBridgeClient.hasTermuxRunPermission(this)
        termuxRunPermission.value = runPermissionGranted
        if (!runPermissionGranted) {
            termuxProbeStatus.value = "UNKNOWN"
        }
        storageInfo.value = if (storagePermission) {
            readStorageInfo()
        } else {
            StorageReadState.Unavailable("Chưa cấp quyền truy cập bộ nhớ LOCAL")
        }
    }

    private fun checkStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }.onFailure {
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                1001
            )
        }
    }

    private fun readStorageInfo(): StorageReadState = try {
        val st = StatFs(Environment.getExternalStorageDirectory().path)
        val total = st.totalBytes
        require(total > 0L) { "StatFs trả về tổng dung lượng không hợp lệ" }
        val free = st.availableBytes.coerceIn(0L, total)
        val used = (total - free).coerceIn(0L, total)
        StorageReadState.Ready(
            StorageInfo(
                usedBytes = used,
                totalBytes = total,
                freeBytes = free,
                ratio = used.toFloat() / total.toFloat()
            )
        )
    } catch (e: Exception) {
        StorageReadState.Unavailable(
            e.message?.take(180) ?: "Không đọc được dung lượng LOCAL qua StatFs"
        )
    }
}
