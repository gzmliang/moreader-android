package com.moyue.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CopyAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.moyue.app.data.BookRepository
import com.moyue.app.ui.BookmarksScreen
import com.moyue.app.ui.CloudShelfScreen
import com.moyue.app.ui.FlashcardScreen
import com.moyue.app.ui.LibraryScreen
import com.moyue.app.ui.LibraryViewModelFactory
import com.moyue.app.ui.ReaderScreen
import com.moyue.app.ui.VocabularyScreen
import com.moyue.app.ui.theme.MoreaderTheme
import com.moyue.app.util.LocaleHelper
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class MainActivity : ComponentActivity() {

    private lateinit var repository: BookRepository
    private var sharedUris by mutableStateOf<List<Uri>>(emptyList())

    companion object {
        private const val TAG = "CrashHandler"
    }

    // Override attachBaseContext to wrap with our locale — this is the
    // standard Android approach that works reliably on all API levels.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.moyue.DebugHookBridge.onCreate(this)
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Install crash handler — writes crash log to file so user can copy on next launch
        val crashLogFile = File(getCacheDir(), "crash_log.txt")
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                crashLogFile.writeText("Thread: ${thread.name}\n\n${sw.toString()}")
            } catch (_: Exception) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        repository = BookRepository(applicationContext)

        // Handle shared files from other apps
        handleIntent(intent)

        // Check for previous crash log and pass to Compose
        val previousCrash = if (crashLogFile.exists()) {
            runCatching { crashLogFile.readText() }.getOrNull()
        } else null
        previousCrash?.let { crashLogFile.delete() }

        // Clean up old fetch logs silently
        val oldFetchLog = File(getCacheDir(), "flashcard_fetch_log.txt")
        if (oldFetchLog.exists()) oldFetchLog.delete()

        setContent {
            MoreaderTheme {
                MoreaderApp(repository, this@MainActivity, sharedUris, previousCrash) { sharedUris = emptyList() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        Log.i("MainActivity", "handleIntent action=${intent.action}, data=${intent.data}")
        when (intent.action) {
            Intent.ACTION_SEND -> {
                // Single file shared
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uri ->
                    Log.i("MainActivity", "ACTION_SEND uri=$uri")
                    sharedUris = listOf(uri)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                // Multiple files shared
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris ->
                    Log.i("MainActivity", "ACTION_SEND_MULTIPLE uris=$uris")
                    sharedUris = uris
                }
            }
            Intent.ACTION_VIEW -> {
                // File opened from file manager
                intent.data?.let { uri ->
                    Log.i("MainActivity", "ACTION_VIEW uri=$uri")
                    sharedUris = listOf(uri)
                }
            }
        }
    }
}

sealed class Screen {
    data object Library : Screen()
    data class Reader(
        val bookId: String,
        val isPdf: Boolean? = null,
        val initialChapterIndex: Int = -1,
        val initialParagraphIndex: Int = -1,
    ) : Screen()
    data object Bookmarks : Screen()
    data object Vocabulary : Screen()
    data object Flashcards : Screen()
    data object CloudShelf : Screen()
    data object QuizPapers : Screen()
}

@Composable
fun MoreaderApp(
    repository: BookRepository,
    activity: ComponentActivity,
    sharedUris: List<Uri> = emptyList(),
    previousCrash: String? = null,
    onSharedUrisConsumed: () -> Unit = {},
) {
    // Navigation stack: push screens, pop on back
    var navStack by remember { mutableStateOf(listOf<Screen>(Screen.Library)) }
    val currentScreen = navStack.lastOrNull() ?: Screen.Library
    var showCrashDialog by remember { mutableStateOf(previousCrash != null) }
    var crashText by remember { mutableStateOf(previousCrash ?: "") }

    fun navigateTo(screen: Screen) {
        navStack = navStack + screen
    }

    // Intercept system back gesture / back button — pop stack, only exit at root
    BackHandler(enabled = navStack.size > 1) {
        navStack = navStack.dropLast(1)
    }

    when (currentScreen) {
        is Screen.Library -> {
            LibraryScreen(
                onOpenBook = { bookId, isPdf -> navigateTo(Screen.Reader(bookId, isPdf = isPdf)) },
                onOpenBookmarks = { navigateTo(Screen.Bookmarks) },
                onOpenVocabulary = { navigateTo(Screen.Vocabulary) },
                onOpenFlashcards = { navigateTo(Screen.Flashcards) },
                onOpenCloudShelf = { navigateTo(Screen.CloudShelf) },
                onOpenQuizPapers = { navigateTo(Screen.QuizPapers) },
                repository = repository,
                sharedUris = sharedUris,
                onSharedUrisConsumed = onSharedUrisConsumed,
                onLanguageSwitch = {
                    activity.recreate()
                },
            )
        }
        is Screen.Reader -> {
            val bookState by produceState<com.moyue.app.data.models.Book?>(initialValue = null, currentScreen.bookId) {
                value = repository.getBook(currentScreen.bookId)
            }
            val currentBook = bookState
            val isPdf = currentScreen.isPdf ?: (currentBook?.filePath?.endsWith(".pdf", ignoreCase = true) == true)

            if (currentBook == null && currentScreen.isPdf == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (isPdf) {
                com.moyue.app.ui.PdfReaderScreen(
                    bookId = currentScreen.bookId,
                    repository = repository,
                    onBack = { navStack = navStack.dropLast(1) }
                )
            } else {
                ReaderScreen(
                    bookId = currentScreen.bookId,
                    repository = repository,
                    onBack = { navStack = navStack.dropLast(1) },
                    initialChapterIndex = currentScreen.initialChapterIndex,
                    initialParagraphIndex = currentScreen.initialParagraphIndex,
                )
            }
        }
        is Screen.Bookmarks -> {
            BookmarksScreen(
                repository = repository,
                onBack = { navStack = navStack.dropLast(1) },
                onNavigateToBookmark = { bookId, chapterIndex, progress ->
                    navigateTo(Screen.Reader(bookId, initialChapterIndex = chapterIndex, initialParagraphIndex = 0))
                }
            )
        }
        is Screen.Vocabulary -> {
            VocabularyScreen(
                repository = repository,
                onBack = { navStack = navStack.dropLast(1) }
            )
        }
        is Screen.Flashcards -> {
            FlashcardScreen(
                repository = repository,
                onBack = { navStack = navStack.dropLast(1) }
            )
        }
        is Screen.QuizPapers -> {
            com.moyue.ai.ui.QuizPapersStandaloneScreen(
                onBack = { navStack = navStack.dropLast(1) }
            )
        }
        is Screen.CloudShelf -> {
            CloudShelfScreen(
                viewModel = androidx.lifecycle.viewmodel.compose.viewModel(
                    factory = LibraryViewModelFactory(repository)
                ),
                onBack = { navStack = navStack.dropLast(1) },
                onOpenBook = { bookId -> navigateTo(Screen.Reader(bookId)) },
            )
        }
    }

    // Show crash dialog from previous session
    if (showCrashDialog && crashText.isNotEmpty()) {
        CrashDialog(
            errorText = crashText,
            onDismiss = { showCrashDialog = false }
        )
    }
}

@Composable
private fun CrashDialog(errorText: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("💥", fontSize = 24.sp)
                Spacer(Modifier.width(8.dp))
                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.crash_dialog_title), color = Color(0xFFD32F2F))
            }
        },
        text = {
            Column {
                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.crash_dialog_message), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 250.dp)
                        .background(Color(0xFFF5F5F5), shape = MaterialTheme.shapes.small)
                ) {
                    LazyColumn(modifier = Modifier.padding(8.dp)) {
                        item {
                            Text(errorText, fontSize = 10.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = Color(0xFF333333))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(errorText))
                        copied = true
                    }
                ) {
                    Icon(Icons.Default.CopyAll, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (copied) androidx.compose.ui.res.stringResource(com.moyue.app.R.string.crash_dialog_copied) else androidx.compose.ui.res.stringResource(com.moyue.app.R.string.crash_dialog_copy))
                }
                Button(onClick = onDismiss) { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close)) }
            }
        }
    )
}
