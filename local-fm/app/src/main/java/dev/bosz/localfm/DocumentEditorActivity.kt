package dev.bosz.localfm

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import java.io.File

/**
 * Cua so trinh soan thao / xem tai lieu doc lap theo tung tep (moi tep 1 the da nhiem rieng).
 * Mo nhieu tep khong de nhau; quay lai Local FM duyet tiep khong mat tep dang sua.
 */
class DocumentEditorActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = parseSource(intent)
        if (source == null) {
            Toast.makeText(this, "Không đọc được nguồn tài liệu để mở", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Dat ten the da nhiem theo dung ten tep de de phan biet khi mo nhieu cua so
        runCatching {
            val label = "${source.displayName} • Local FM"
            val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder()
                    .setLabel(label)
                    .setPrimaryColor(AndroidColor.parseColor("#12161F"))
                    .build()
            } else {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription(label, null, AndroidColor.parseColor("#12161F"))
            }
            setTaskDescription(desc)
        }

        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = AndroidColor.parseColor("#090B10")
            window.navigationBarColor = AndroidColor.parseColor("#090B10")
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = FmTheme.c.accent,
                    background = FmTheme.c.bg,
                    surface = FmTheme.c.surface,
                    surfaceVariant = FmTheme.c.surfaceAlt,
                    onPrimary = FmTheme.c.bg,
                    onBackground = FmTheme.c.textMain,
                    onSurface = FmTheme.c.textMain
                )
            ) {
                DocumentStudioOverlay(
                    source = source,
                    onStatus = { msg ->
                        if (msg.isNotBlank()) {
                            Toast.makeText(this@DocumentEditorActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onSaved = {
                        FileOps.invalidateMtimeCache()
                        TermuxSafOps.invalidateMtimeCache()
                    },
                    onBackToApp = {
                        val back = Intent(this@DocumentEditorActivity, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        }
                        runCatching { startActivity(back) }
                    },
                    onClose = {
                        finishAndRemoveTask()
                    }
                )
            }
        }
    }

    companion object {
        private const val EXTRA_KIND = "doc_kind"
        private const val EXTRA_PATH = "doc_path"
        private const val EXTRA_URI = "doc_uri"
        private const val EXTRA_NAME = "doc_name"
        private const val EXTRA_SIZE = "doc_size"
        private const val EXTRA_FORCE_TEXT = "doc_force_text"

        private const val KIND_LOCAL = "local"
        private const val KIND_SAF = "saf"
        private const val KIND_DEEP = "deep"

        private fun uniqueKeyOf(src: DocSource): String = when (src) {
            is DocSource.Local -> {
                val p = runCatching { src.file.canonicalPath }.getOrElse { src.file.path }
                "local:$p:${src.forceTextEditor}"
            }
            is DocSource.Saf -> "saf:${src.uri}:${src.forceTextEditor}"
            is DocSource.Deep -> "deep:${src.path}:${src.forceTextEditor}"
        }

        fun launch(context: Context, src: DocSource) {
            val key = uniqueKeyOf(src)
            val intent = Intent(context, DocumentEditorActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.Builder()
                    .scheme("localfm-doc")
                    .authority("open")
                    .appendPath(Uri.encode(key))
                    .build()
                // Moi tep tao 1 the da nhiem rieng; mo lai dung tep do thi nhay vao dung the cu (intoExisting)
                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_FORCE_TEXT, src.forceTextEditor)
                when (src) {
                    is DocSource.Local -> {
                        putExtra(EXTRA_KIND, KIND_LOCAL)
                        putExtra(EXTRA_PATH, src.file.path)
                        putExtra(EXTRA_NAME, src.file.name)
                    }
                    is DocSource.Saf -> {
                        putExtra(EXTRA_KIND, KIND_SAF)
                        putExtra(EXTRA_URI, src.uri.toString())
                        putExtra(EXTRA_NAME, src.name)
                        putExtra(EXTRA_SIZE, src.size)
                        clipData = ClipData.newRawUri(src.name, src.uri)
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }
                    is DocSource.Deep -> {
                        putExtra(EXTRA_KIND, KIND_DEEP)
                        putExtra(EXTRA_PATH, src.path)
                        putExtra(EXTRA_NAME, src.name)
                        putExtra(EXTRA_SIZE, src.size)
                    }
                }
            }
            runCatching { context.startActivity(intent) }.onFailure {
                Toast.makeText(context, "Không mở được cửa sổ soạn thảo: ${it.message}", Toast.LENGTH_SHORT).show()
            }
        }

        private fun parseSource(intent: Intent?): DocSource? {
            if (intent == null) return null
            val kind = intent.getStringExtra(EXTRA_KIND) ?: return null
            val forceText = intent.getBooleanExtra(EXTRA_FORCE_TEXT, false)
            return when (kind) {
                KIND_LOCAL -> {
                    val p = intent.getStringExtra(EXTRA_PATH) ?: return null
                    DocSource.Local(File(p), forceTextEditor = forceText)
                }
                KIND_SAF -> {
                    val u = intent.getStringExtra(EXTRA_URI)?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        ?: return null
                    val name = intent.getStringExtra(EXTRA_NAME) ?: "tep_termux"
                    val size = intent.getLongExtra(EXTRA_SIZE, 0L)
                    DocSource.Saf(u, name, size, forceTextEditor = forceText)
                }
                KIND_DEEP -> {
                    val p = intent.getStringExtra(EXTRA_PATH) ?: return null
                    val name = intent.getStringExtra(EXTRA_NAME) ?: File(p).name
                    val size = intent.getLongExtra(EXTRA_SIZE, 0L)
                    DocSource.Deep(p, name, size, forceTextEditor = forceText)
                }
                else -> null
            }
        }
    }
}
