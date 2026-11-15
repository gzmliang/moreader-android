package com.moyue.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import com.moyue.app.data.BookRepository
import com.moyue.app.data.models.*
import com.moyue.app.reader.EpubWebView
import com.moyue.app.reader.repositoryRef
import com.moyue.app.ui.components.TtsSettingsSheet
import com.moyue.ai.ui.AiReadingScreen
import com.moyue.ai.service.BookTextExtractor
import com.moyue.app.tts.EdgeTTSProvider
import java.lang.ref.WeakReference

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: String,
    repository: BookRepository,
    onBack: () -> Unit,
    initialChapterIndex: Int = -1,
    initialParagraphIndex: Int = -1,
    viewModel: ReaderViewModel = viewModel(
        key = "reader_$bookId",
        factory = ReaderViewModelFactory(repository, LocalContext.current.applicationContext as android.app.Application)
    ),
) {
    LaunchedEffect(repository) { repositoryRef = WeakReference(repository) }
    LaunchedEffect(bookId) { viewModel.loadBook(bookId) }

    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Navigate to bookmark position if provided from bookmarks list
    LaunchedEffect(initialChapterIndex, bookId, state.isLoading) {
        if (initialChapterIndex >= 0 && !state.isLoading) {
            viewModel.navigateToBookmarkPosition(initialChapterIndex, initialParagraphIndex)
        }
    }
    val highlights by viewModel.loadedHighlights.collectAsStateWithLifecycle()
    val allBookHighlights by repository.getHighlightsForBook(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current

    // Pass Activity context to ViewModel for System TTS initialization
    LaunchedEffect(Unit) {
        val activity = context as? android.app.Activity
        if (activity != null) {
            viewModel.setActivityContext(activity)
        }
    }

    // Load highlights when chapter changes
    LaunchedEffect(state.currentChapterIndex, state.currentHtml) {
        if (state.currentHtml != null && !state.isLoading) {
            viewModel.loadHighlightsForChapter()
        }
    }

    // Fullscreen: hide system status bar and navigation bar
    var showFullscreenHint by remember { mutableStateOf(false) }
    var showAiCompanion by remember { mutableStateOf(false) }
    var isToolbarVisible by rememberSaveable { mutableStateOf(false) }
    var showDictLangMenu by remember { mutableStateOf(false) }
    var showParagraphMenu by rememberSaveable { mutableStateOf(false) }
    var clickedParagraphIndex by rememberSaveable { mutableStateOf(-1) }
    // 15秒自动消失
    LaunchedEffect(showParagraphMenu) {
        if (showParagraphMenu) {
            kotlinx.coroutines.delay(15_000)
            showParagraphMenu = false
        }
    }
    val view = LocalView.current
    LaunchedEffect(state.isFullscreen) {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val insetsController = WindowCompat.getInsetsController(window, view)
            if (state.isFullscreen) {
                // Hide status bar and navigation bar
                insetsController.hide(
                    WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.navigationBars()
                )
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                showFullscreenHint = true
                kotlinx.coroutines.delay(2000)
                showFullscreenHint = false
            } else {
                // Show status bar and navigation bar
                insetsController.show(
                    WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.navigationBars()
                )
            }
        }
    }

    // TTS highlight index
    val ttsHighlightIdx = if (state.currentChapterIndex < state.chapters.size) state.ttsCurrentIdx else -1

    // Vocab notebook plan picker (when adding word from book)
    if (state.showVocabPlanPicker) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissVocabPlanPicker() },
            title = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.vocab_notebook_pick_title)) },
            text = {
                Column {
                    state.vocabPlanOptions.forEach { plan ->
                        val displayName = if (plan == "默认") androidx.compose.ui.res.stringResource(com.moyue.app.R.string.flashcard_plan_default) else plan
                        TextButton(
                            onClick = { viewModel.addVocabulary(plan) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(displayName, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissVocabPlanPicker() }) {
                    Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.cancel))
                }
            }
        )
    }

    // Translation result panel (紧凑浮窗设计，右上角关闭按钮，横屏下极大释放正文视野)
    if (state.showTranslationPanel) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { viewModel.dismissTranslationPanel() },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .heightIn(min = 120.dp, max = 340.dp)
                    .padding(vertical = 8.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    // ── 顶部栏：模式标题 / 朗读 / 复制 / 加生词本 / 右上角关闭 ──
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = when (state.translationMode) {
                                "translate" -> androidx.compose.ui.res.stringResource(com.moyue.app.R.string.ai_translate_title)
                                "dictionary" -> androidx.compose.ui.res.stringResource(com.moyue.app.R.string.explain_title)
                                "analyze" -> androidx.compose.ui.res.stringResource(com.moyue.app.R.string.grammar_title)
                                else -> androidx.compose.ui.res.stringResource(com.moyue.app.R.string.ai_translate_title)
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // 朗读
                            if (state.selectedText != null) {
                                IconButton(
                                    onClick = { viewModel.speakTranslationText(state.selectedText!!) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.VolumeUp, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_tts_speak), tint = Color(0xFF059669), modifier = Modifier.size(18.dp))
                                }
                            }
                            // 复制
                            if (state.translationResult != null) {
                                IconButton(
                                    onClick = {
                                        val clip = android.content.ClipData.newPlainText("Dictionary Result", state.translationResult)
                                        (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)?.setPrimaryClip(clip)
                                        android.widget.Toast.makeText(context, context.getString(com.moyue.app.R.string.copied), android.widget.Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.action_copy), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                }
                            }
                            // 加生词本
                            IconButton(
                                onClick = { viewModel.showVocabPlanPicker() },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.vocabulary_add), tint = Color(0xFF059669), modifier = Modifier.size(19.dp))
                            }
                            // 右上角轻巧关闭叉叉
                            IconButton(
                                onClick = { viewModel.dismissTranslationPanel() },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    // ── 目标语言切换（微型胶囊） ──
                    if (state.translationMode == "dictionary") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clickable { showDictLangMenu = true }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val currentLang = com.moyue.app.translate.OnlineBilingualDictionary.SUPPORTED_LANGUAGES.find {
                                        it.code.equals(state.dictionaryTargetLang, ignoreCase = true)
                                    }
                                    Text(
                                        text = "${androidx.compose.ui.res.stringResource(com.moyue.app.R.string.dict_target_lang_label)}: ${currentLang?.displayName ?: state.dictionaryTargetLang}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                                }
                            }
                            DropdownMenu(
                                expanded = showDictLangMenu,
                                onDismissRequest = { showDictLangMenu = false }
                            ) {
                                com.moyue.app.translate.OnlineBilingualDictionary.SUPPORTED_LANGUAGES.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.displayName, fontSize = 12.sp) },
                                        onClick = {
                                            showDictLangMenu = false
                                            viewModel.setDictionaryTargetLang(lang.code)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // ── 结果与原文内容（可平滑滚动区域） ──
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (state.isTranslating) {
                            Row(
                                modifier = Modifier.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.translating), fontSize = 13.sp)
                            }
                        }
                        if (state.translationResult != null) {
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(
                                    text = state.translationResult!!,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Main layout
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.showBookmarkToast) {
        if (state.showBookmarkToast) {
            snackbarHostState.showSnackbar(state.bookmarkToastMsg)
        }
    }
    LaunchedEffect(state.showVocabToast) {
        if (state.showVocabToast) {
            snackbarHostState.showSnackbar(state.vocabToastMsg)
            viewModel.dismissVocabToast()
        }
    }
    
    // Show navigation hint after jumping — persistent, no auto-dismiss
    var showNavHint by rememberSaveable { mutableStateOf(true) }
    var prevNavEntry by remember { mutableStateOf<NavHistoryEntry?>(null) }
    var prevNavHistorySize by remember { mutableStateOf(0) }
    var webViewInstance by remember { mutableStateOf<android.webkit.WebView?>(null) }
    
    LaunchedEffect(state.navHistory) {
        if (state.navHistory.size > prevNavHistorySize && state.navHistory.isNotEmpty()) {
            // New entry pushed → show back button
            prevNavEntry = state.navHistory.last()
            showNavHint = true
            prevNavHistorySize = state.navHistory.size
        } else if (state.navHistory.size < prevNavHistorySize) {
            // Entry popped (went back)
            prevNavHistorySize = state.navHistory.size
            prevNavEntry = state.navHistory.lastOrNull()
        }
        // No auto-dismiss — stays until user taps back or closes
    }
    
    Scaffold(
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        val insets = WindowInsets.systemBars.asPaddingValues()
        val topInset = if (state.isFullscreen) 0.dp else insets.calculateTopPadding()
        val bottomInset = if (state.isFullscreen) 0.dp else insets.calculateBottomPadding()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topInset, bottom = bottomInset)
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val screenWidthDp = maxWidth.value
                val isLargeScreen = screenWidthDp >= 600f
                val isLandscapeReader = screenWidthDp > maxHeight.value
                // 双页开关完全由「设置 > 排版」决定：auto=横屏自动双页(大屏/横屏)，single=永不双页，dual=始终双页
                val isDualPageSpread = when (state.layoutSpreadMode) {
                    "dual" -> true
                    "single" -> false
                    else -> screenWidthDp > maxHeight.value
                }

                var isLayoutOptimizing by remember { mutableStateOf(false) }
                var prevSpreadState by remember { mutableStateOf<Boolean?>(null) }
                LaunchedEffect(isDualPageSpread) {
                    if (prevSpreadState != null && prevSpreadState != isDualPageSpread) {
                        isLayoutOptimizing = true
                    }
                    prevSpreadState = isDualPageSpread
                }

                // 兜底保护：横屏过渡遮罩最多显示 800ms，超时自动解除，绝对不卡住用户
                LaunchedEffect(isLayoutOptimizing) {
                    if (isLayoutOptimizing) {
                        kotlinx.coroutines.delay(800)
                        isLayoutOptimizing = false
                    }
                }

                if (state.isLoading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text(state.loadingMessage, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                            Spacer(Modifier.height(8.dp))
                            Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.large_book_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                        }
                    }
                } else if (state.error != null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(state.error!!, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
                    }
                } else {
                    val baseUrl = state.chapters.getOrNull(state.currentChapterIndex)?.href?.let { href ->
                        val idx = href.lastIndexOf('/')
                        if (idx >= 0) "file:///${href.substring(0, idx + 1)}" else null
                    }
                    
                    val computedLineHeight = when (state.lineHeightMode) {
                    "compact" -> 1.45f
                    "relaxed" -> 2.05f
                    else -> 1.72f
                }

                EpubWebView(
                    htmlContent = state.currentHtml,
                    baseUrl = baseUrl,
                    bgColor = state.theme.bgColor,
                    textColor = state.computedTextColor,
                    fontScale = state.fontSize / 18f,
                    fontFamily = state.fontFamily,
                    fontWeight = state.fontWeight,
                    lineHeightScale = computedLineHeight,
                    isDualPage = isDualPageSpread,
                    onTextSelected = { viewModel.onTextSelected(it) },
                    onLinkClicked = { 
                        val parts = it.split('|')
                        val href = parts.getOrNull(0) ?: it
                        val visiblePara = parts.getOrNull(1)?.toIntOrNull() ?: 0
                        val scrollY = parts.getOrNull(2)?.toIntOrNull() ?: 0
                        val elementTop = parts.getOrNull(3)?.toIntOrNull() ?: -1
                        viewModel.onLinkClicked(href, visiblePara, scrollY, elementTop) 
                    },
                    onParagraphClicked = { idx ->
                        clickedParagraphIndex = idx
                        if (isToolbarVisible && showParagraphMenu) {
                            isToolbarVisible = false
                            showParagraphMenu = false
                        } else {
                            isToolbarVisible = true
                            showParagraphMenu = true
                        }
                    },
                    onPageTurned = {
                        if (isToolbarVisible) {
                            isToolbarVisible = false
                            showParagraphMenu = false
                        }
                    },
                    onScrollToParagraph = { idx -> viewModel.setCurrentParagraph(idx) },
                    ttsHighlightIndex = ttsHighlightIdx,
                    ttsSentenceIdx = state.ttsSentenceIdx,
                    ttsSentenceEnds = state.ttsSentenceEnds,
                    // ★ 当前段落的「清洗后正文」：交给 WebView 里的 JS 建「字符→DOM 落点」地图，
                    //   让高亮和朗读用同一把尺子（根治「这句不亮 / 亮到上一句」的漂移）
                    ttsParaText = state.ttsParagraphs.getOrNull(ttsHighlightIdx) ?: "",
                    scrollToParagraph = if (state.scrollToParagraph >= 0) state.scrollToParagraph else null,
                    onParagraphScrolled = { viewModel.clearScrollToParagraph() },
                    scrollToAnchor = state.scrollToAnchor,
                    onAnchorScrolled = { viewModel.clearScrollToParagraph() },
                    scrollToPixel = if (state.scrollToPixel >= 0) state.scrollToPixel else null,
                    onPixelScrolled = { viewModel.clearScrollToPixel() },
                    scrollToNavEntry = state.scrollToNavEntry,
                    onNavEntryRestored = { viewModel.clearScrollToNavEntry() },
                    onShowFootnote = { text, href, para, sy -> viewModel.showFootnotePreview(text, href, para, sy) },
                    highlightsToRender = highlights.map {
                        com.moyue.app.reader.HighlightSpan(
                            paragraphIndex = it.startParagraph,
                            startOffset = it.startOffset,
                            endOffset = it.endOffset,
                            color = it.color,
                        )
                    },
                    highlightToRemove = state.highlightToRemove?.let { Pair(it.startOffset, it.endOffset) },
                    onPrevChapter = { viewModel.prevChapter() },
                    onNextChapter = { viewModel.nextChapter() },
                    isEinkMode = state.isEinkMode,
                    isDarkTheme = state.theme.isDark,
                    pageAnimationMode = state.pageAnimationMode,
                    clearSelectionTrigger = state.clearSelectionTrigger,
                    pageScrollTrigger = state.pageScrollTrigger,
                    onLayoutReady = { isLayoutOptimizing = false },
                    landOnLastSpread = state.landOnLastSpread,
                    onLandedOnLastSpread = { viewModel.clearLandOnLastSpread() },
                    onWebViewCreated = { webViewInstance = it },
                    modifier = Modifier.fillMaxSize().background(Color(android.graphics.Color.parseColor(state.theme.bgColor))),
                )

                // 横屏 / 双页排版计算过渡遮罩（防止未完成列宽与分页计算时翻页错乱）
                androidx.compose.animation.AnimatedVisibility(
                    visible = isLayoutOptimizing && isDualPageSpread,
                    enter = fadeIn(animationSpec = tween(150)),
                    exit = fadeOut(animationSpec = tween(200)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(android.graphics.Color.parseColor(state.theme.bgColor)).copy(alpha = 0.94f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                            shadowElevation = 4.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_layout_initializing),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                
                // TTS 防误触锁定遮罩 - 半透明覆盖，拦截所有触摸，只留暂停/继续 + 长按解锁
                if (state.ttsLocked) {
                    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
                    var unlockHeld by remember { mutableStateOf(false) }
                    var unlockReady by remember { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.12f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { },
                            ),
                    ) {
                        // 所有控制按钮 - 顶部一排，完全不挡中间高亮区
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 长按解锁
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.White.copy(alpha = 0.25f))
                                    .pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Main)
                                                val change = event.changes.firstOrNull() ?: continue
                                                if (change.pressed) {
                                                    if (!unlockHeld) {
                                                        unlockHeld = true
                                                        unlockReady = false
                                                        scope.launch {
                                                            kotlinx.coroutines.delay(800)
                                                            if (unlockHeld) {
                                                                unlockReady = true
                                                                haptic.performHapticFeedback(
                                                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                                                                )
                                                                viewModel.toggleTtsLock()
                                                            }
                                                        }
                                                    }
                                                    change.consume()
                                                } else {
                                                    unlockHeld = false
                                                    unlockReady = false
                                                }
                                            }
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (unlockReady) Icons.Default.LockOpen else Icons.Default.Lock,
                                        contentDescription = "长按解锁",
                                        tint = if (unlockReady) Color(0xFF4CAF50) else Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (unlockReady) "已解锁" else "长按解锁",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                    )
                                    if (unlockHeld && !unlockReady) {
                                        Spacer(Modifier.width(6.dp))
                                        LinearProgressIndicator(
                                            modifier = Modifier.width(60.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                                            color = Color.White,
                                            trackColor = Color.White.copy(alpha = 0.25f),
                                        )
                                    }
                                }
                            }

                            // 暂停/继续
                            FilledIconButton(
                                onClick = { viewModel.togglePlayPause() },
                                modifier = Modifier.size(56.dp),
                                shape = RoundedCornerShape(28.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color.White.copy(alpha = 0.95f),
                                    contentColor = Color.Black,
                                ),
                            ) {
                                if (state.isTtsGenerating) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(28.dp),
                                        strokeWidth = 3.dp,
                                        color = Color.Black,
                                    )
                                } else {
                                    Icon(
                                        if (state.isTtsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        modifier = Modifier.size(32.dp),
                                        contentDescription = if (state.isTtsPlaying) "暂停" else "继续",
                                    )
                                }
                            }
                        }
                    }
                }
                
                // Floating navigation back button — persistent, stays until user taps back or dismisses
                AnimatedVisibility(
                    visible = showNavHint && state.canGoBack,
                    enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                    exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (state.isFullscreen) 72.dp else 80.dp),
                ) {
                    Surface(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xFF3B82F6).copy(alpha = 0.92f),
                        shadowElevation = 6.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            IconButton(
                                onClick = { viewModel.goBack(); showNavHint = false },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.ArrowBack, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = androidx.compose.ui.res.stringResource(
                                    com.moyue.app.R.string.nav_back_format,
                                    prevNavEntry?.chapterLabel?.substringAfterLast('/')?.substringBeforeLast('.')
                                        ?: androidx.compose.ui.res.stringResource(com.moyue.app.R.string.nav_back_default)
                                ),
                                fontSize = 13.sp,
                                color = Color.White,
                                fontWeight = FontWeight.Medium,
                            )
                            IconButton(
                                onClick = { showNavHint = false },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close), tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                
                // Footnote preview popup (方案 B)
                AnimatedVisibility(
                    visible = state.footnotePreview != null,
                    enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                    exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = if (state.isFullscreen) 24.dp else 76.dp),
                ) {
                    val preview = state.footnotePreview
                    if (preview != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 520.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceColorAtElevation(6.dp),
                            shadowElevation = 8.dp,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MenuBook,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.footnote_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.dismissFootnotePreview() },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.footnote_dismiss),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 160.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    Text(
                                        text = preview.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        lineHeight = 22.sp,
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = { viewModel.dismissFootnotePreview() },
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.footnote_dismiss))
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Button(
                                        onClick = { viewModel.onFootnoteGoTo(preview.targetHref) },
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.footnote_go_to))
                                    }
                                }
                            }
                        }
                    }
                }

                // Paragraph click floating chip — non-blocking, auto-dismiss 3s
                // 当出现注释弹窗时主动避让错开，绝不遮挡 Note 弹窗及操作按钮
                val paragraphMenuBottom = if (state.footnotePreview != null) {
                    if (state.isFullscreen) 240.dp else 290.dp
                } else {
                    if (isToolbarVisible) 88.dp else 28.dp
                }
                AnimatedVisibility(
                    visible = showParagraphMenu && clickedParagraphIndex >= 0 && state.footnotePreview == null,
                    enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
                    exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = paragraphMenuBottom),
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        shadowElevation = 6.dp,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 4.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Main: read from this paragraph
                            TextButton(
                                onClick = {
                                    showParagraphMenu = false
                                    isToolbarVisible = false
                                    viewModel.readFromParagraph(clickedParagraphIndex)
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    androidx.compose.ui.res.stringResource(com.moyue.app.R.string.read_from_here),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            // Bookmark
                            IconButton(
                                onClick = {
                                    viewModel.setCurrentParagraph(clickedParagraphIndex)
                                    viewModel.addBookmark()
                                    showParagraphMenu = false
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Outlined.BookmarkBorder,
                                    contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_list_title),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                            // Close
                            IconButton(
                                onClick = { 
                                    showParagraphMenu = false 
                                    isToolbarVisible = false
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Close,
                                    contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
                }

                // Fullscreen exit button — semi-transparent X at bottom center
                if (state.isFullscreen) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                            .clickable(onClick = { viewModel.toggleFullscreen() })
                            .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_exit_fullscreen),
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }



                // TOC overlay
            AnimatedVisibility(
                visible = state.showTocPanel,
                enter = slideInHorizontally(initialOffsetX = { -it }),
                exit = slideOutHorizontally(targetOffsetX = { -it }),
                modifier = Modifier.fillMaxHeight().width(280.dp),
            ) {
                TocDrawer(state.toc, state.chapters.getOrNull(state.currentChapterIndex)?.href,
                    onNavigate = { viewModel.navigateToChapter(it) }, onClose = { viewModel.toggleTocPanel() })
            }

            // Bookmark panel (slide from right)
            AnimatedVisibility(
                visible = state.showBookmarkPanel,
                enter = slideInHorizontally(initialOffsetX = { it }),
                exit = slideOutHorizontally(targetOffsetX = { it }),
                modifier = Modifier.fillMaxHeight().width(300.dp).align(Alignment.CenterEnd),
            ) {
                val bookmarks by repository.getBookmarksForBook(state.book?.id ?: "").collectAsStateWithLifecycle(initialValue = emptyList())
                val scope = rememberCoroutineScope()
                BookmarkPanel(
                    bookmarks = bookmarks,
                    onNavigate = { viewModel.navigateToBookmark(it) },
                    onDelete = { bookmark ->
                        scope.launch { repository.deleteBookmark(bookmark.id) }
                    },
                    onClose = { viewModel.toggleBookmarkPanel() },
                )
            }

            // Highlight panel (slide from right, same as bookmarks)
            AnimatedVisibility(
                visible = state.showHighlightPanel,
                enter = slideInHorizontally(initialOffsetX = { it }),
                exit = slideOutHorizontally(targetOffsetX = { it }),
                modifier = Modifier.fillMaxHeight().width(300.dp).align(Alignment.CenterEnd),
            ) {
                val hlScope = rememberCoroutineScope()
                HighlightPanel(
                    highlights = allBookHighlights,
                    onNavigate = { viewModel.navigateToHighlight(it) },
                    onDelete = { highlight -> viewModel.deleteHighlight(highlight) },
                    onClose = { viewModel.toggleHighlightPanel() },
                )
            }

            // TTS Settings overlay (includes theme picker now)
            // 横屏：右侧抽屉（宽约 420dp，贴右全高）；竖屏：保持原底部弹出
            AnimatedVisibility(
                visible = state.showTtsSettingsPanel,
                enter = if (isLandscapeReader) slideInHorizontally(initialOffsetX = { it }) else slideInVertically(initialOffsetY = { it }),
                exit = if (isLandscapeReader) slideOutHorizontally(targetOffsetX = { it }) else slideOutVertically(targetOffsetY = { it }),
                modifier = if (isLandscapeReader) {
                    // 横屏：右侧抽屉，键盘不干预（小键盘由输入法自己悬浮在右下角）
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                } else {
                    Modifier.align(Alignment.BottomCenter).imePadding()
                },
            ) {
                TtsSettingsSheet(
                    currentProvider = state.ttsProvider, ttsSpeed = state.ttsSpeed,
                    edgeEndpoint = state.edgeTtsEndpoint, edgeVoice = state.edgeTtsVoice,
                    aiEndpoint = state.aiVoiceEndpoint, aiApiKey = state.aiVoiceApiKey,
                    aiModel = state.aiVoiceModel, aiVoice = state.aiVoiceId,
                    customEndpoint = state.customTtsEndpoint, customApiKey = state.customTtsApiKey,
                    customModel = state.customTtsModel, customVoice = state.customTtsVoice,
                    systemTtsVoice = state.systemTtsVoice,
                    llmConfig = state.llmConfig,
                    // Local AI
                    translateEngine = state.translateEngine,
                    localAiModelName = state.localAiModelName,
                    localAiGpuLayers = state.localAiGpuLayers,
                    currentTheme = state.theme,
                    currentTextBrightness = state.textBrightness,
                    onProviderChange = { viewModel.setTTSProvider(it) },
                    onSpeedChange = { viewModel.setTTSSpeed(it) },
                    onEdgeConfigChange = { ep, v -> viewModel.updateEdgeTTSConfig(ep, v) },
                    onAIVoiceConfigChange = { ep, key, m, v -> viewModel.updateAIVoiceConfig(ep, key, m, v) },
                    onCustomTTSConfigChange = { ep, key, m, v -> viewModel.updateCustomTTSConfig(ep, key, m, v) },
                    onSystemVoiceChange = { viewModel.setSystemTTSVoice(it) },
                    onLLMConfigChange = { viewModel.updateLLMConfig(it) },
                    onTranslateEngineChange = { viewModel.setTranslateEngine(it) },
                    onLocalAiModelSelect = { uri ->
                        kotlinx.coroutines.GlobalScope.launch { viewModel.loadLocalAiModel(uri) }
                    },
                    onLocalAiModelUnload = { viewModel.unloadLocalAiModel() },
                    getLocalAiLogs = { viewModel.getLocalAiLogs() },
                    clearLocalAiLogs = { viewModel.clearLocalAiLogs() },
                    onGpuLayersChange = { viewModel.setGpuLayers(it) },
                    onThemeChange = { viewModel.setTheme(it) },
                    onTextBrightnessChange = { viewModel.setTextBrightness(it) },
                    isEinkMode = state.isEinkMode,
                    onEinkModeChange = { viewModel.setEinkMode(it) },
                    onRecordingClick = { viewModel.showRecordingDialog() },
                    onBrowseRecordingsClick = { viewModel.showRecordingManager() },
                    onClose = { viewModel.toggleTtsSettingsPanel() },
                    landscapeDrawer = isLandscapeReader,
                )
            }

            // Typography & Spread Layout BottomSheet (Aa)
            if (state.showTypographyPanel) {
                com.moyue.ui.components.TypographySheet(
                    fontSize = state.fontSize,
                    fontFamily = state.fontFamily,
                    fontWeight = state.fontWeight,
                    layoutSpreadMode = state.layoutSpreadMode,
                    lineHeightMode = state.lineHeightMode,
                    pageAnimationMode = state.pageAnimationMode,
                    isLargeScreen = isLargeScreen,
                    landscapeLimitWidth = isLandscapeReader,
                    isEinkMode = state.isEinkMode,
                    currentTheme = state.theme,
                    onFontSizeChange = { viewModel.setFontSize(it) },
                    onFontFamilyChange = { viewModel.setFontFamily(it) },
                    onFontWeightChange = { viewModel.setFontWeight(it) },
                    onLineHeightChange = { viewModel.setLineHeightMode(it) },
                    onLayoutSpreadModeChange = { viewModel.setLayoutSpreadMode(it) },
                    onPageAnimationModeChange = { viewModel.setPageAnimationMode(it) },
                    onClose = { viewModel.toggleTypographyPanel() }
                )
            }

            // Recording choice dialog
            if (state.showRecordingDialog) {
                com.moyue.app.ui.components.RecordDialog(
                    bookTitle = state.book?.title ?: "",
                    currentChapterLabel = state.chapters.getOrNull(state.currentChapterIndex)?.id ?: "",
                    totalChapters = state.chapters.size,
                    currentChapterIndex = state.currentChapterIndex,
                    onDismiss = { viewModel.hideRecordingDialog() },
                    onStartRecording = { isFullBook -> viewModel.startRecording(isFullBook) },
                )
            }

            // Recording progress dialog
            if (state.isRecording || state.recordingResult != null) {
                val progressState = if (state.isRecording) {
                    com.moyue.app.ui.components.RecordingState.Progress(
                        chapterLabel = state.recordingChapterLabel,
                        isFullBook = state.recordingIsFullBook,
                        progress = com.moyue.app.tts.TtsRecorder.Progress(
                            totalSegments = state.recordingTotalSegments.coerceAtLeast(1),
                            currentSegment = state.recordingCompletedSegments,
                            currentText = state.recordingCurrentText,
                            bytesWritten = state.recordingBytesWritten,
                        ),
                    )
                } else {
                    val result = state.recordingResult ?: ""
                    when {
                        result.startsWith("success:") -> {
                            val path = result.removePrefix("success:")
                            val file = java.io.File(path)
                            com.moyue.app.ui.components.RecordingState.Done(
                                file = file,
                                segments = state.recordingCompletedSegments,
                                sizeKB = state.recordingBytesWritten / 1024,
                            )
                        }
                        result == "cancelled" -> com.moyue.app.ui.components.RecordingState.Error(
                            message = "录制已取消",
                        )
                        result.startsWith("error:") -> com.moyue.app.ui.components.RecordingState.Error(
                            message = result.removePrefix("error:"),
                        )
                        else -> com.moyue.app.ui.components.RecordingState.Error(
                            message = "未知状态",
                        )
                    }
                }
                com.moyue.app.ui.components.RecordingProgressDialog(
                    state = progressState,
                    onCancel = { viewModel.cancelRecording() },
                    onDismiss = { viewModel.clearRecordingResult() },
                    onPlayRecording = { file ->
                        // Handled internally by RecordingProgressDialog
                    },
                )
            }

            // Recording Manager Screen
            if (state.showRecordingManager) {
                val context = androidx.compose.ui.platform.LocalContext.current
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(androidx.compose.material3.MaterialTheme.colorScheme.surface),
                ) {
                    com.moyue.app.ui.components.RecordingManagerScreen(
                        recordings = state.recordingsList,
                        onPlay = { file ->
                            val uri = androidx.core.content.FileProvider.getUriForFile(
                                context, "${context.packageName}.fileprovider", file
                            )
                            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "audio/mpeg")
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(intent)
                        },
                        onDelete = { file -> viewModel.deleteRecording(file) },
                        onShare = { file -> viewModel.shareRecording(file) },
                        onBack = { viewModel.hideRecordingManager() },
                    )
                }
            }

            // AI Companion Screen
            if (showAiCompanion) {
                var extractedText by remember { mutableStateOf("") }
                LaunchedEffect(state.currentHtml) {
                    extractedText = BookTextExtractor.extractChapterText(
                        html = state.currentHtml ?: "",
                        fallbackText = state.ttsParagraphs.joinToString("\n\n")
                    )
                }

                val currentChTitle = "Chapter ${state.currentChapterIndex + 1}"
                val currentEdgeTTS = (viewModel.getProvider() as? EdgeTTSProvider)

                AiReadingScreen(
                    bookId = bookId,
                    bookTitle = state.book?.title ?: "Book",
                    chapterIndex = state.currentChapterIndex,
                    chapterTitle = currentChTitle,
                    chapterText = extractedText,
                    bookDao = repository.dao,
                    edgeTTS = currentEdgeTTS,
                    isEinkMode = state.isEinkMode,
                    readerTheme = state.theme,
                    bookRepository = repository,
                    edgeEndpoint = state.edgeTtsEndpoint,
                    edgeVoice = state.edgeTtsVoice,
                    paragraphs = state.ttsParagraphs,
                    currentParagraphIndex = state.currentParagraphIndex,
                    selectedText = state.selectedText,
                    onDismiss = { 
                        showAiCompanion = false 
                        viewModel.refreshEinkMode()
                    }
                )
            }

            // ★ v1.0.1：语音生成中提示（首次生成较慢时给明确反馈；生成期间播放键已被闸门拦住，
            //   不会重现「等不及多点一次 → 两份声音此起彼伏」。这里不拦截触摸，不影响翻页看原文。）
            if (state.isTtsGenerating) {
                var showGeneratingUi by remember { mutableStateOf(false) }
                LaunchedEffect(state.isTtsGenerating) {
                    if (state.isTtsGenerating) {
                        kotlinx.coroutines.delay(600)
                        if (state.isTtsGenerating) showGeneratingUi = true
                    } else {
                        showGeneratingUi = false
                    }
                }
                if (showGeneratingUi) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.Black.copy(alpha = 0.85f),
                            tonalElevation = 8.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    androidx.compose.ui.res.stringResource(com.moyue.app.R.string.tts_generating),
                                    color = Color.White,
                                    fontSize = 14.sp,
                                )
                                Spacer(Modifier.width(12.dp))
                                Button(
                                    onClick = { viewModel.ttsStop() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.18f),
                                        contentColor = Color.White,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        "⏹ " + androidx.compose.ui.res.stringResource(com.moyue.app.R.string.tts_cancel_generating),
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Selection toolbar — floating overlay with vertical drag gesture & book-level persistence
            if (state.showSelectionMenu && state.selectedText != null && !state.isTtsPlaying && !state.isTtsPaused) {
                val existingHighlight = viewModel.getExistingHighlightForSelection()
                val density = androidx.compose.ui.platform.LocalDensity.current
                val toolbarHeight = 46.dp
                val topSafePadding = 12.dp
                val bottomSafePadding = 12.dp

                val maxAvailableHeightPx = with(density) {
                    (maxHeight - toolbarHeight - topSafePadding - bottomSafePadding).toPx().coerceAtLeast(0f)
                }
                val topSafePaddingPx = with(density) { topSafePadding.toPx() }
                // 划词胶囊里横向滚动区的最大宽度：可用宽度 - 固定项（把手/分割线/⋮/✕/内边距）
                val scrollAreaMaxWidth = (maxWidth - 112.dp).coerceAtLeast(120.dp)

                var currentRatio by remember(state.book?.id, state.selectionMenuYRatio) {
                    mutableFloatStateOf(state.selectionMenuYRatio)
                }

                val currentOffsetY = with(density) {
                    (topSafePaddingPx + currentRatio * maxAvailableHeightPx).toDp()
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset(y = currentOffsetY),
                    contentAlignment = Alignment.Center,
                ) {
                    val capsuleBg = Color(android.graphics.Color.parseColor(state.theme.bgColor)).copy(alpha = 0.98f)
                    Surface(
                        modifier = Modifier
                            .wrapContentWidth()
                            .padding(horizontal = 10.dp)
                            .draggable(
                                orientation = Orientation.Vertical,
                                state = rememberDraggableState { delta ->
                                    if (maxAvailableHeightPx > 0f) {
                                        val deltaRatio = delta / maxAvailableHeightPx
                                        currentRatio = (currentRatio + deltaRatio).coerceIn(0f, 1f)
                                    }
                                },
                                onDragStopped = {
                                    viewModel.saveSelectionMenuYRatio(currentRatio)
                                }
                            ),
                        shadowElevation = 8.dp,
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        color = capsuleBg,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 拖动指示把手
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(16.dp)
                                    .padding(start = 2.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            )

                            // 动作按钮区：一条横向滚动区，滑一下就能看到全部动作（不再需要点「展开」）
                            Box(modifier = Modifier.width(scrollAreaMaxWidth)) {
                                Row(
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                            // 竖排三点：既提示「后面还有菜单」，点开就是完整动作清单（小屏/滑不动时的兜底）
                            var showAllActions by remember { mutableStateOf(false) }
                            Box {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { showAllActions = true },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "⋮",
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF1D4ED8),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showAllActions,
                                    onDismissRequest = { showAllActions = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.dictionary)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.translate("dictionary") },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.read_aloud)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.readSelection(state.selectedText!!) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.translate_free)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.translate("free") },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.translate_ai)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.translate("translate") },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_add)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.addHighlight() },
                                    )
                                    if (existingHighlight != null) {
                                        DropdownMenuItem(
                                            text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_remove)) },
                                            onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.removeHighlight(existingHighlight) },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.vocabulary_add)) },
                                        onClick = { showAllActions = false; viewModel.showVocabPlanPicker() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("📋 " + androidx.compose.ui.res.stringResource(com.moyue.app.R.string.action_copy)) },
                                        onClick = { showAllActions = false; viewModel.copySelectedText() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.transcribe)) },
                                        onClick = { showAllActions = false; viewModel.dismissSelectionMenu(); viewModel.transcribeSelection() },
                                    )
                                }
                            }

                                    // 1. 词典
                                    TextButton(
                                        onClick = { viewModel.dismissSelectionMenu(); viewModel.translate("dictionary") },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF8B5CF6)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.dictionary), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    // 2. 朗读
                                    TextButton(
                                        onClick = { viewModel.dismissSelectionMenu(); viewModel.readSelection(state.selectedText!!) },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF059669)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.read_aloud), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    // 3. 翻译（免费通道，零配置；不需要任何 Key）
                                    TextButton(
                                        onClick = { viewModel.dismissSelectionMenu(); viewModel.translate("free") },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF3B82F6)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.translate_free), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    // 4. 高亮（多色）：已有则取消；没有则点色点直接添加对应颜色
                                    if (existingHighlight != null) {
                                        TextButton(
                                            onClick = {
                                                viewModel.dismissSelectionMenu()
                                                viewModel.removeHighlight(existingHighlight)
                                            },
                                            colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFE6A800)),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text(
                                                androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_remove),
                                                fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
                                            )
                                        }
                                    } else {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            com.moyue.app.data.models.HighlightPalette.all.forEach { swatch ->
                                                Box(
                                                    modifier = Modifier
                                                        .padding(horizontal = 3.dp)
                                                        .size(20.dp)
                                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                                        .background(Color(swatch.argb))
                                                        .border(
                                                            1.dp,
                                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                                            androidx.compose.foundation.shape.CircleShape
                                                        )
                                                        .clickable {
                                                            viewModel.dismissSelectionMenu()
                                                            viewModel.addHighlight(swatch.argb)
                                                        }
                                                )
                                            }
                                        }
                                    }

                                    // 5. 生词本
                                    TextButton(
                                        onClick = { viewModel.showVocabPlanPicker() },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF7C4DFF)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(13.dp), tint = Color(0xFF7C4DFF))
                                        Spacer(Modifier.width(2.dp))
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.vocabulary_add), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    // 6. AI 翻译（走用户配置的 LLM，质量更高）
                                    TextButton(
                                        onClick = { viewModel.dismissSelectionMenu(); viewModel.translate("translate") },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF6366F1)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.translate_ai), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    // 7. 复制
                                    TextButton(
                                        onClick = { viewModel.copySelectedText() },
                                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text("📋 " + androidx.compose.ui.res.stringResource(com.moyue.app.R.string.action_copy), fontSize = 11.sp, maxLines = 1)
                                    }

                                    // 8. 转写
                                    TextButton(
                                        onClick = { viewModel.dismissSelectionMenu(); viewModel.transcribeSelection() },
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF59E0B)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.transcribe), fontSize = 11.sp, maxLines = 1)
                                    }
                                }

                                // 右边缘渐隐：暗示「后面还有动作，可以左右滑」
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .height(30.dp)
                                        .width(16.dp)
                                        .background(
                                            androidx.compose.ui.graphics.Brush.horizontalGradient(
                                                listOf(Color.Transparent, capsuleBg)
                                            )
                                        )
                                )
                            }

                            // 极细竖直分割线
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 2.dp)
                                    .width(1.dp)
                                    .height(16.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            )

                            // Close button (✕) — 一键关闭浮窗并取消划选高亮（常驻右侧）
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { viewModel.dismissSelectionAndClear() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating TopAppBar overlay
            AnimatedVisibility(
                visible = !state.isFullscreen && isToolbarVisible,
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Surface(
                    color = Color(android.graphics.Color.parseColor(state.theme.bgColor)),
                    shadowElevation = 4.dp,
                ) {
                    TopAppBar(
                        title = {
                            Text(
                                text = state.book?.title ?: androidx.compose.ui.res.stringResource(com.moyue.app.R.string.loading),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.back)) } },
                        actions = {
                            IconButton(onClick = { showAiCompanion = true }) {
                                val textColor = Color(android.graphics.Color.parseColor(state.theme.textColor))
                                // 暗色主题下墨水屏的黑字不可用（黑压黑），改用主题前景色
                                val einkBtn = state.isEinkMode && !state.theme.isDark
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = if (einkBtn) Color.Transparent else textColor.copy(alpha = 0.08f),
                                    border = BorderStroke(
                                        width = 1.2.dp,
                                        color = if (einkBtn) Color.Black else textColor.copy(alpha = 0.65f)
                                    ),
                                    modifier = Modifier.padding(horizontal = 2.dp)
                                ) {
                                    Text(
                                        text = "AI",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Black,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                                        letterSpacing = 0.8.sp,
                                        color = if (einkBtn) Color.Black else textColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            IconButton(onClick = { viewModel.toggleFullscreen() }) { Icon(Icons.Default.Fullscreen, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_fullscreen)) }
                            IconButton(onClick = { viewModel.toggleBookmarkPanel() }) { Icon(Icons.Outlined.BookmarkBorder, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_list_title)) }
                            IconButton(onClick = { viewModel.toggleHighlightPanel() }) { Icon(Icons.Default.Star, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_list_title)) }
                            IconButton(onClick = { viewModel.toggleTocPanel() }) { Icon(Icons.Default.List, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.table_of_contents)) }
                            IconButton(onClick = { viewModel.toggleTtsSettingsPanel() }) { Icon(Icons.Default.Settings, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_settings_title)) }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = Color(android.graphics.Color.parseColor(state.theme.textColor)),
                            actionIconContentColor = Color(android.graphics.Color.parseColor(state.theme.textColor)),
                            navigationIconContentColor = Color(android.graphics.Color.parseColor(state.theme.textColor)),
                        ),
                    )
                }
            }

            // Floating BottomBar overlay
            AnimatedVisibility(
                visible = !state.isFullscreen && isToolbarVisible,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    // Debug Log panel
                    AnimatedVisibility(visible = state.showTtsDebugLog && !state.isFullscreen) {
                        Surface(tonalElevation = 4.dp, color = Color(0xFF1A1A2E)) {
                            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).padding(8.dp).verticalScroll(rememberScrollState())) {
                                Text(text = state.ttsDebugLog.ifEmpty { androidx.compose.ui.res.stringResource(com.moyue.app.R.string.debug_no_log) },
                                    fontSize = 10.sp, color = Color(0xFF00FF88),
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, lineHeight = 14.sp)
                            }
                        }
                        Surface(color = Color(0xFF2A2A3E)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_offset), fontSize = 11.sp, color = Color(0xFF888888))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { viewModel.decreaseHighlightOffset() }, modifier = Modifier.size(28.dp)) { Text("-", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                    Text("${state.ttsHighlightOffset}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(horizontal = 8.dp))
                                    IconButton(onClick = { viewModel.increaseHighlightOffset() }, modifier = Modifier.size(28.dp)) { Text("+", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                }
                            }
                        }
                        Surface(color = Color(0xFF1A1A2E)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.End) {
                                TextButton(
                                    onClick = {
                                        viewModel.copyTtsDebugLog()
                                        android.widget.Toast.makeText(context, "TTS 日志已复制!", android.widget.Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("📋 复制 TTS 日志", fontSize = 10.sp, color = Color(0xFF888888))
                                }
                            }
                        }
                    }

                    ReaderBottomBar(
                        currentIndex = state.currentChapterIndex, totalChapters = state.chapters.size,
                        fontSize = state.fontSize,
                        isTtsPlaying = state.isTtsPlaying, isTtsPaused = state.isTtsPaused,
                        isTtsGenerating = state.isTtsGenerating,
                        isTtsLocked = state.ttsLocked,
                        onPrevPage = { isToolbarVisible = false; viewModel.pageUp() },
                        onNextPage = { isToolbarVisible = false; viewModel.pageDown() },
                        onPrevChapter = { isToolbarVisible = false; viewModel.prevChapter() },
                        onNextChapter = { isToolbarVisible = false; viewModel.nextChapter() },
                        onOpenTypography = { viewModel.toggleTypographyPanel() },
                        onPlayPause = {
                            viewModel.togglePlayPause()
                            if (!state.isTtsPlaying) {
                                isToolbarVisible = false
                                showParagraphMenu = false
                            }
                        },
                        onStop = { viewModel.ttsStop() },
                        onToggleLock = { viewModel.toggleTtsLock() },
                        onNavigateToChapter = { idx ->
                            isToolbarVisible = false
                            val ch = state.chapters.getOrNull(idx)
                            if (ch != null) viewModel.navigateToChapter(ch.href)
                        },
                        bookProgress = if (state.chapters.isNotEmpty()) (state.currentChapterIndex + 1).toFloat() / state.chapters.size else 0f,
                        bgColor = state.theme.bgColor,
                        textColor = state.theme.textColor,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ReaderBottomBar(
    currentIndex: Int, totalChapters: Int, fontSize: Int,
    isTtsPlaying: Boolean, isTtsPaused: Boolean, isTtsGenerating: Boolean = false,
    isTtsLocked: Boolean,
    onPrevPage: () -> Unit, onNextPage: () -> Unit,
    onPrevChapter: () -> Unit, onNextChapter: () -> Unit,
    onOpenTypography: () -> Unit,
    onPlayPause: () -> Unit, onStop: () -> Unit,
    onToggleLock: () -> Unit,
    onNavigateToChapter: (Int) -> Unit,
    bookProgress: Float,
    bgColor: String,
    textColor: String,
) {
    Surface(
        color = Color(android.graphics.Color.parseColor(bgColor)),
        shadowElevation = 4.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            // Book progress — thin bar with small thumb, continuous drag
            val barTextColor = Color(android.graphics.Color.parseColor(textColor))
            val progressColor = Color(0xFF333333) // Dark/black line
            val trackColor = barTextColor.copy(alpha = 0.1f)
            var trackWidth by remember { mutableStateOf(0f) }
            var lastDragChapter by remember { mutableStateOf(-1) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${(bookProgress * 100).toInt()}%", fontSize = 9.sp, color = barTextColor, modifier = Modifier.width(30.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(16.dp) // Larger touch area
                        .onGloballyPositioned { coords -> trackWidth = coords.size.width.toFloat() }
                        .pointerInput(trackWidth, totalChapters, currentIndex) {
                            if (trackWidth <= 0 || totalChapters <= 0) return@pointerInput
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull() ?: break
                                    
                                    if (event.type == PointerEventType.Release || event.type == PointerEventType.Unknown) {
                                        lastDragChapter = -1
                                        break
                                    }
                                    
                                    if (event.type == PointerEventType.Press || event.type == PointerEventType.Move) {
                                        change.consume()
                                        val x = change.position.x.coerceIn(0f, trackWidth)
                                        val ratio = x / trackWidth
                                        val chapter = (ratio * totalChapters).toInt().coerceIn(0, totalChapters - 1)
                                        // Only navigate when chapter actually changes (prevents spam)
                                        if (chapter != lastDragChapter) {
                                            lastDragChapter = chapter
                                            if (chapter != currentIndex) onNavigateToChapter(chapter)
                                        }
                                    }
                                }
                            }
                        }
                ) {
                    // Track background — centered vertically
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .height(3.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(2.dp))
                            .background(trackColor)
                    )
                    // Progress fill — centered vertically
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .height(3.dp)
                            .fillMaxWidth(bookProgress)
                            .clip(RoundedCornerShape(2.dp))
                            .background(progressColor)
                    )
                    // Small thumb indicator — positioned via Row + Spacer trick
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxSize()
                    ) {
                        Spacer(modifier = Modifier.fillMaxHeight().weight(if (bookProgress > 0.001f) bookProgress else 0.001f))
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(progressColor)
                        )
                        Spacer(modifier = Modifier.fillMaxHeight().weight(if (bookProgress < 0.999f) 1f - bookProgress else 0.001f))
                    }
                }
                Text("${currentIndex + 1}/$totalChapters", fontSize = 9.sp, color = barTextColor, modifier = Modifier.width(36.dp), textAlign = TextAlign.End)
            }

            // Control buttons — adaptive layout with Page & Chapter hierarchy
            CompositionLocalProvider(
                androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement provides false
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    // Helper: uniform weight button
                    @androidx.compose.runtime.Composable
                    fun EqualButton(onClick: () -> Unit, enabled: Boolean = true, content: @androidx.compose.runtime.Composable () -> Unit) {
                        androidx.compose.material3.IconButton(
                            onClick = onClick,
                            modifier = Modifier.weight(1f).size(36.dp),
                            enabled = enabled,
                        ) { content() }
                    }

                    // 1. 最外侧左边：上一页 (‹ / ChevronLeft)
                    EqualButton(onPrevPage) {
                        Icon(
                            Icons.Default.ChevronLeft,
                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_prev_page),
                            tint = barTextColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    // 2. 次外侧左边：上一章 (« / FirstPage)
                    EqualButton(onPrevChapter, enabled = currentIndex > 0) {
                        Icon(
                            Icons.Default.FirstPage,
                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_prev_chapter),
                            tint = if (currentIndex > 0) barTextColor.copy(alpha = 0.85f) else barTextColor.copy(alpha = 0.25f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // 3. Aa 排版与字体中心胶囊按钮
                    Box(modifier = Modifier.weight(1.3f), contentAlignment = Alignment.Center) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = barTextColor.copy(alpha = 0.09f),
                            border = BorderStroke(1.dp, barTextColor.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenTypography)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = "Aa",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                                    color = barTextColor
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "$fontSize",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = barTextColor.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }

                    // 4. TTS: 播放 / 暂停
                    if (isTtsPlaying || isTtsPaused || isTtsGenerating) {
                        EqualButton(onClick = { if (!isTtsLocked) onPlayPause() }) {
                            if (isTtsGenerating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    if (isTtsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isTtsPlaying) androidx.compose.ui.res.stringResource(com.moyue.app.R.string.pause) else androidx.compose.ui.res.stringResource(com.moyue.app.R.string.resume),
                                    tint = if (isTtsLocked) barTextColor.copy(alpha = 0.3f) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        EqualButton(onPlayPause) {
                            Icon(
                                Icons.Default.VolumeUp,
                                contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.play_chapter),
                                tint = barTextColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // 5. TTS: 停止 (仅播放或生成中出现)
                    if (isTtsPlaying || isTtsPaused || isTtsGenerating) {
                        EqualButton(onClick = { if (!isTtsLocked) onStop() }) {
                            Icon(
                                Icons.Default.Stop,
                                contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.stop),
                                tint = if (isTtsLocked) MaterialTheme.colorScheme.error.copy(alpha = 0.3f) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // 6. TTS: 锁定 (防误触，仅播放或生成中出现)
                    if (isTtsPlaying || isTtsPaused || isTtsGenerating) {
                        EqualButton(onToggleLock) {
                            Icon(
                                if (isTtsLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                                contentDescription = "锁定",
                                tint = if (isTtsLocked) MaterialTheme.colorScheme.primary else barTextColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // 7. 次外侧右边：下一章 (» / LastPage)
                    EqualButton(onNextChapter, enabled = currentIndex < totalChapters - 1) {
                        Icon(
                            Icons.Default.LastPage,
                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_next_chapter),
                            tint = if (currentIndex < totalChapters - 1) barTextColor.copy(alpha = 0.85f) else barTextColor.copy(alpha = 0.25f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // 8. 最外侧右边：下一页 (› / ChevronRight)
                    EqualButton(onNextPage) {
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.reader_next_page),
                            tint = barTextColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TocDrawer(toc: List<TocEntry>, currentChapterHref: String?, onNavigate: (String) -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxHeight(), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.table_of_contents), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close)) }
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(toc) { _, entry ->
                    val isActive = currentChapterHref?.let { href ->
                        entry.href == href || href.endsWith(entry.href) || entry.href.endsWith(href) || entry.href.substringBefore('#') == href || href == entry.href.substringBefore('#')
                    } ?: false
                    ListItem(
                        headlineContent = { Text(entry.label, fontSize = (14 - entry.level).coerceAtLeast(12).sp, fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.fillMaxWidth().clickable { onNavigate(entry.href) }.background(if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f) else Color.Transparent),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarkPanel(
    bookmarks: List<Bookmark>,
    onNavigate: (Bookmark) -> Unit,
    onDelete: (Bookmark) -> Unit,
    onClose: () -> Unit,
) {
    val dateFormat = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
    var deleteTarget by remember { mutableStateOf<Bookmark?>(null) }

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_delete_title)) },
            text = { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget?.let { onDelete(it) }
                    deleteTarget = null
                }) { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.cancel)) } },
        )
    }

    Surface(Modifier.fillMaxHeight(), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_list_title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close)) }
            }
            HorizontalDivider()
            if (bookmarks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(bookmarks, key = { b: Bookmark -> b.id }) { bookmark ->
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            onClick = { onNavigate(bookmark) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = bookmark.chapterTitle ?: androidx.compose.ui.res.stringResource(com.moyue.app.R.string.bookmark_chapter_format, bookmark.chapterIndex + 1),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (bookmark.paragraphText != null) {
                                        Text(
                                            text = bookmark.paragraphText,
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(
                                            com.moyue.app.R.string.bookmark_paragraph_format,
                                            dateFormat.format(java.util.Date(bookmark.createdAt)),
                                            bookmark.paragraphIndex + 1,
                                        ),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                IconButton(onClick = { deleteTarget = bookmark }) {
                                    Icon(Icons.Default.Delete, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.delete), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun HighlightPanel(
    highlights: List<Highlight>,
    onNavigate: (Highlight) -> Unit,
    onDelete: (Highlight) -> Unit,
    onClose: () -> Unit,
) {
    Surface(Modifier.fillMaxHeight(), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_list_title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.close)) }
            }
            HorizontalDivider()
            if (highlights.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(highlights, key = { h: Highlight -> h.id }) { highlight ->
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            onClick = { onNavigate(highlight) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFFFC107), modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.highlight_chapter_format, highlight.chapterIndex + 1),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = highlight.text,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                IconButton(onClick = { onDelete(highlight) }) {
                                    Icon(Icons.Default.Delete, contentDescription = androidx.compose.ui.res.stringResource(com.moyue.app.R.string.delete), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
