package com.moyue.ai.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moyue.ai.data.AiCacheRepository
import com.moyue.ai.data.QuizPaperRepository
import com.moyue.ai.model.AiConfig
import com.moyue.ai.model.AiQuizResult
import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizQuestion
import com.moyue.ai.model.QuizReportRecord
import com.moyue.ai.model.QuizRules
import com.moyue.ai.model.StudyInsightResult
import com.moyue.ai.service.AiPromptBuilder
import com.moyue.ai.service.BookTextExtractor
import com.moyue.ai.service.LlmClient
import com.moyue.ai.service.TocLabelFormat
import com.moyue.ai.ui.components.InteractiveQuizDialog
import com.moyue.ai.util.QuizExporter
import com.moyue.app.R
import com.moyue.app.data.BookRepository
import com.moyue.app.tts.SegmentTtsPlayer
import kotlinx.coroutines.launch

@Composable
fun QuizTabContent(
    bookId: String,
    bookTitle: String,
    chapterIndex: Int,
    chapterTitle: String,
    chapterText: String,
    repository: AiCacheRepository,
    config: AiConfig,
    isEink: Boolean,
    textSizeSp: Float,
    displayMode: String = "bilingual",
    bookRepository: BookRepository? = null,
    edgeEndpoint: String = "",
    edgeVoice: String = "zh-CN-XiaoxiaoNeural",
    paragraphs: List<String> = emptyList(),
    currentParagraphIndex: Int = 0,
    selectedText: String? = null,
    onDisplayModeChange: (String) -> Unit = {},
    initialDifficulty: String? = null,
    initialCount: Int? = null,
    initialScope: String? = null,
    isPdfMode: Boolean = false,
    onTriggerPdfRecreate: (() -> Unit)? = null,
    onQuizCompleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 「我的试卷」仓库：每次出题都另存一份独立卷子，与上面的 quiz 缓存互不影响
    val paperRepo = remember { QuizPaperRepository(context) }

    var selectedScope by remember { mutableStateOf(initialScope ?: repository.getLastQuizScope(bookId)) } // "chapter", "book", or "range:start:end"
    var questionCount by remember { mutableIntStateOf(initialCount ?: repository.getLastQuizCount(bookId)) }
    var difficulty by remember { mutableStateOf(initialDifficulty ?: repository.getLastQuizDifficulty(bookId)) } // "Basic", "Intermediate", "Advanced"
    var feedbackMode by remember { mutableStateOf(QuizRules.normalizeMode(repository.getQuizFeedbackMode())) } // "submit"(默认) or "instant"
    var quizTtsEnabled by remember { mutableStateOf(repository.getQuizTtsEnabled()) } // 题目朗读全局开关
    var showInteractiveDialog by remember { mutableStateOf(false) }

    // 章节目录（用于自定义章节下拉选择真实章节名）
    var tocEntries by remember { mutableStateOf<List<com.moyue.app.data.models.TocEntry>>(emptyList()) }
    LaunchedEffect(bookId) {
        if (bookRepository != null) {
            val list = bookRepository.parseToc(bookId)
            if (list.isNotEmpty()) {
                tocEntries = list
            } else {
                val spine = bookRepository.parseSpine(bookId)
                tocEntries = spine.map { com.moyue.app.data.models.TocEntry("Chapter ${it.index + 1}", it.href, 0) }
            }
        }
    }

    // 真实正文章节索引（过滤封面/版权页/目录页等附属页，避免下拉里出现无关章节）
    val chapterIndices = remember(tocEntries) {
        TocLabelFormat.bodyIndices(tocEntries.map { it.label })
    }

    // 自定义章节范围与自定义题数弹窗状态
    var showRangeDialog by remember { mutableStateOf(false) }
    var showCountDialog by remember { mutableStateOf(false) }
    var showClearCacheConfirmDialog by remember { mutableStateOf(false) }
    var selectedStartIndex by remember { mutableIntStateOf(0) } // 0-based
    var selectedEndIndex by remember { mutableIntStateOf(0) }   // 0-based
    var customCountText by remember { mutableStateOf("") }
    val invalidRangeMsg = stringResource(R.string.ai_quiz_range_invalid)

    var quizResult by remember {
        mutableStateOf(repository.getQuiz(bookId, chapterIndex, selectedScope, questionCount, difficulty))
    }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // 当前这份题目对应的「我的试卷」卷子 id：出题时记录，作答/交卷直接回写
    var activePaperId by remember { mutableStateOf<String?>(null) }

    // User answers: questionId -> selectedOption ("A", "B", etc.)
    val userAnswers = remember {
        mutableStateMapOf<Int, String>().apply {
            putAll(repository.getQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty))
        }
    }
    var isSubmitted by remember { mutableStateOf(false) }

    // ── 题目朗读（独立播放器：不占用、不修改阅读器正在用的音色）──
    val ttsPlayer = remember(edgeEndpoint, edgeVoice) { SegmentTtsPlayer(edgeEndpoint, edgeVoice) }
    var speakingKey by remember { mutableStateOf<String?>(null) }
    val ttsUnavailable = stringResource(R.string.ai_tts_unavailable)
    DisposableEffect(Unit) {
        onDispose { ttsPlayer.destroy() }
    }

    fun speak(key: String, segments: List<String>) {
        if (speakingKey == key) {          // 再点一次同一个喇叭 = 停止
            ttsPlayer.stop()
            speakingKey = null
            return
        }
        speakingKey = key
        ttsPlayer.speak(
            texts = segments,
            onStart = { speakingKey = key },
            onDone = { if (speakingKey == key) speakingKey = null },
            onError = {
                if (speakingKey == key) speakingKey = null
                Toast.makeText(context, ttsUnavailable, Toast.LENGTH_SHORT).show()
            }
        )
    }

    fun stopSpeaking() {
        ttsPlayer.stop()
        speakingKey = null
    }

    LaunchedEffect(bookId, chapterIndex, selectedScope, questionCount, difficulty) {
        quizResult = repository.getQuiz(bookId, chapterIndex, selectedScope, questionCount, difficulty)
        // 对上同一位置的已有卷子（没重新出题也能把作答/成绩写回去）
        activePaperId = paperRepo.findTargetPaperId(bookId, selectedScope, chapterIndex)
        userAnswers.clear()
        val draft = repository.getQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty)
        if (draft.isNotEmpty()) {
            userAnswers.putAll(draft)
        }
        isSubmitted = false
        stopSpeaking()
    }

    val warningUnanswered = stringResource(R.string.ai_quiz_unanswered_warning)
    val lockedHint = stringResource(R.string.ai_quiz_locked_hint)
    // 「我的试卷」范围标签用的文案（先在此处解析，避免在下方的普通函数里硬编码中文）
    val paperLabelEntireBook = stringResource(R.string.ai_scope_book_short)
    val paperLabelRangeFormat = stringResource(R.string.ai_scope_custom_format)
    val paperLabelInteractive = stringResource(R.string.ai_papers_label_interactive)
    val paperLabelPage = stringResource(R.string.ai_papers_label_page)

    /** 把 scope 转成卷子卡片上显示的范围标签（文案全部取自 i18n，不硬编码中文） */
    fun buildPaperLabel(sc: String): String = when {
        sc == "book" -> paperLabelEntireBook
        sc.startsWith("range:") -> {
            val parts = sc.split(":")
            val s0 = parts.getOrNull(1)?.toIntOrNull() ?: 1
            val e0 = parts.getOrNull(2)?.toIntOrNull() ?: s0
            val sTitle = tocEntries.getOrNull(s0 - 1)?.label?.trim()
            val eTitle = tocEntries.getOrNull(e0 - 1)?.label?.trim()
            when {
                sTitle != null && eTitle != null && s0 == e0 -> sTitle
                sTitle != null && eTitle != null -> "$sTitle ~ $eTitle"
                else -> java.lang.String.format(paperLabelRangeFormat, s0, e0)
            }
        }
        sc == "interactive" -> "$paperLabelInteractive · $chapterTitle"
        sc == "page" -> "$paperLabelPage · $chapterTitle"
        else -> chapterTitle
    }

    /**
     * 把刚生成的题目存进「我的试卷」。
     * 同一本书、同一范围、同一章节重出时**覆盖旧卷**（题目换新、清空作答、保留历次成绩），
     * 不会在列表里堆积一串空卷；并把该卷 id 记为当前卷，供作答/交卷回写。
     * 只做加法：不影响 repository.saveQuiz 的缓存逻辑。
     */
    fun archiveToPapers(result: AiQuizResult, label: String, src: String = "epub") {
        if (result.questions.isEmpty()) return
        val paper = paperRepo.upsertFromQuizResult(
            quiz = result,
            bookTitle = bookTitle,
            chapterTitle = chapterTitle,
            scopeLabel = label,
            source = src
        )
        activePaperId = paper.id
    }

    fun submitAll() {
        if (isSubmitted) return              // ★ 提交后不再重复记分（旧版即时模式每点一下记一条）
        val questions = quizResult?.questions ?: return
        if (!QuizRules.canSubmit(userAnswers.size, questions.size)) {
            Toast.makeText(context, warningUnanswered, Toast.LENGTH_SHORT).show()
            return
        }

        val correctCount = QuizRules.score(questions, userAnswers.toMap())

        stopSpeaking()
        isSubmitted = true
        repository.clearQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty)

        // ★ 交卷回写「我的试卷」：先确保卷子与刚做的这份题目完全一致（同书同范围覆盖旧卷、保留历次成绩），
        //   再记一次成绩 —— 这样从主菜单「我的试卷」进去看到的就是「已交 x/y」与当次作答，不用重做第二遍。
        val submittedQuiz = quizResult
        if (submittedQuiz != null) {
            runCatching {
                val paper = paperRepo.upsertFromQuizResult(
                    quiz = submittedQuiz,
                    bookTitle = bookTitle,
                    chapterTitle = chapterTitle,
                    scopeLabel = buildPaperLabel(submittedQuiz.scope),
                    source = if (isPdfMode) "pdf" else "epub"
                )
                paperRepo.recordAttempt(
                    paper.id,
                    QuizAttempt(score = correctCount, total = questions.size, answers = userAnswers.toMap())
                )
                paperRepo.saveAnswers(paper.id, userAnswers.toMap())
                activePaperId = paper.id
            }
        }

        // Save report to history
        val reportChapterTitle = when {
            selectedScope == "book" -> "Entire Book"
            selectedScope.startsWith("range:") -> {
                val parts = selectedScope.split(":")
                val s = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val e = parts.getOrNull(2)?.toIntOrNull() ?: s
                "Chapter $s - $e"
            }
            else -> chapterTitle
        }
        val report = QuizReportRecord(
            bookId = bookId,
            bookTitle = bookTitle,
            chapterTitle = reportChapterTitle,
            scope = selectedScope,
            difficulty = difficulty,
            score = correctCount,
            totalCount = questions.size,
            questions = questions,
            userAnswers = userAnswers.toMap()
        )
        repository.addQuizReport(report)
        onQuizCompleted()
    }

    fun startGenerateQuiz() {
        isLoading = true
        errorMessage = null
        userAnswers.clear()
        isSubmitted = false
        repository.clearQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty)
        scope.launch {
            val textToAnalyze = when {
                selectedScope == "book" -> {
                    BookTextExtractor.extractBookOverview(bookRepository, bookId, bookTitle, chapterText)
                }
                selectedScope.startsWith("range:") -> {
                    val parts = selectedScope.split(":")
                    val s = parts.getOrNull(1)?.toIntOrNull() ?: 1
                    val e = parts.getOrNull(2)?.toIntOrNull() ?: s
                    BookTextExtractor.extractChapterRangeContent(
                        bookRepository,
                        bookId,
                        bookTitle,
                        s,
                        e,
                        chapterText
                    )
                }
                else -> {
                    chapterText
                }
            }
            val promptTitle = when {
                selectedScope == "book" -> bookTitle
                selectedScope.startsWith("range:") -> {
                    val parts = selectedScope.split(":")
                    val s = parts.getOrNull(1) ?: "1"
                    val e = parts.getOrNull(2) ?: s
                    "$bookTitle (Ch. $s - $e)"
                }
                else -> "$bookTitle - $chapterTitle"
            }
            val (sys, usr) = AiPromptBuilder.buildQuizPrompt(
                config = config,
                title = promptTitle,
                text = textToAnalyze,
                count = questionCount,
                difficulty = difficulty,
                scope = selectedScope
            )
            val res = LlmClient().chatCompletion(config, sys, usr, responseJson = true)
            isLoading = false
            res.fold(
                onSuccess = { json ->
                    val parsed = AiPromptBuilder.parseQuizResponse(json, bookId, chapterIndex, selectedScope, questionCount, difficulty)
                    repository.saveQuiz(parsed)
                    archiveToPapers(parsed, buildPaperLabel(selectedScope))
                    quizResult = parsed
                    userAnswers.clear()
                    isSubmitted = false
                },
                onFailure = { errorMessage = it.localizedMessage }
            )
        }
    }

    fun rerollInteractiveQuiz() {
        val current = quizResult ?: return
        if (current.scope != "interactive" || current.interactiveKeyPoints.isEmpty()) {
            showInteractiveDialog = true
            return
        }
        isLoading = true
        errorMessage = null
        userAnswers.clear()
        isSubmitted = false
        stopSpeaking()
        scope.launch {
            val textToAnalyze = if (paragraphs.isNotEmpty()) {
                val start = currentParagraphIndex.coerceIn(0, maxOf(0, paragraphs.size - 1))
                val slice = paragraphs.subList(start, (start + 5).coerceAtMost(paragraphs.size)).filter { it.isNotBlank() }
                if (slice.isNotEmpty()) slice.joinToString("\n\n") else chapterText
            } else {
                chapterText
            }
            val (sys, usr) = AiPromptBuilder.buildInteractiveQuizPrompt(
                config = config,
                title = "$bookTitle - $chapterTitle",
                text = textToAnalyze,
                keyPoints = current.interactiveKeyPoints,
                count = current.count,
                difficulty = current.difficulty,
                scope = "interactive",
                userInstruction = current.userInstruction,
                avoidQuestions = current.questions.map { it.questionOriginal }
            )
            val res = LlmClient().chatCompletion(config, sys, usr, responseJson = true)
            isLoading = false
            res.fold(
                onSuccess = { json ->
                    val parsed = AiPromptBuilder.parseQuizResponse(json, bookId, chapterIndex, "interactive", current.count, current.difficulty)
                    val enriched = parsed.copy(
                        interactiveSummary = current.interactiveSummary,
                        interactiveKeyPoints = current.interactiveKeyPoints,
                        userInstruction = current.userInstruction
                    )
                    repository.saveQuiz(enriched)
                    archiveToPapers(enriched, buildPaperLabel(enriched.scope))
                    quizResult = enriched
                    userAnswers.clear()
                    isSubmitted = false
                },
                onFailure = { errorMessage = it.localizedMessage }
            )
        }
    }

    // 针对交卷后根据错题数或自定义题数快速补测新题
    fun generateRetestQuiz(count: Int) {
        val current = quizResult ?: return
        isLoading = true
        errorMessage = null
        userAnswers.clear()
        isSubmitted = false
        stopSpeaking()
        scope.launch {
            val isInteractive = current.scope == "interactive"
            val textToAnalyze = if (isInteractive && paragraphs.isNotEmpty()) {
                val start = currentParagraphIndex.coerceIn(0, maxOf(0, paragraphs.size - 1))
                val slice = paragraphs.subList(start, (start + 5).coerceAtMost(paragraphs.size)).filter { it.isNotBlank() }
                if (slice.isNotEmpty()) slice.joinToString("\n\n") else chapterText
            } else {
                when {
                    selectedScope == "book" -> BookTextExtractor.extractBookOverview(bookRepository, bookId, bookTitle, chapterText)
                    selectedScope.startsWith("range:") -> {
                        val parts = selectedScope.split(":")
                        val s = parts.getOrNull(1)?.toIntOrNull() ?: 1
                        val e = parts.getOrNull(2)?.toIntOrNull() ?: s
                        BookTextExtractor.extractChapterRangeContent(bookRepository, bookId, bookTitle, s, e, chapterText)
                    }
                    else -> chapterText
                }
            }
            val promptTitle = "$bookTitle - $chapterTitle"
            val (sys, usr) = if (isInteractive) {
                AiPromptBuilder.buildInteractiveQuizPrompt(
                    config = config,
                    title = promptTitle,
                    text = textToAnalyze,
                    keyPoints = current.interactiveKeyPoints,
                    count = count,
                    difficulty = current.difficulty,
                    scope = "interactive",
                    userInstruction = current.userInstruction.ifBlank { "Reinforce missed points." },
                    avoidQuestions = current.questions.map { it.questionOriginal }
                )
            } else {
                AiPromptBuilder.buildInteractiveQuizPrompt(
                    config = config,
                    title = promptTitle,
                    text = textToAnalyze,
                    keyPoints = emptyList(),
                    count = count,
                    difficulty = difficulty,
                    scope = selectedScope,
                    userInstruction = "This is an adaptive retest. Focus on fresh angles and avoid duplicate questions.",
                    avoidQuestions = current.questions.map { it.questionOriginal }
                )
            }
            val res = LlmClient().chatCompletion(config, sys, usr, responseJson = true)
            isLoading = false
            res.fold(
                onSuccess = { json ->
                    val parsed = AiPromptBuilder.parseQuizResponse(
                        json,
                        bookId,
                        chapterIndex,
                        if (isInteractive) "interactive" else selectedScope,
                        count,
                        if (isInteractive) current.difficulty else difficulty
                    )
                    val enriched = if (isInteractive) {
                        parsed.copy(
                            interactiveSummary = current.interactiveSummary,
                            interactiveKeyPoints = current.interactiveKeyPoints,
                            userInstruction = current.userInstruction
                        )
                    } else parsed
                    repository.saveQuiz(enriched)
                    archiveToPapers(enriched, buildPaperLabel(enriched.scope))
                    quizResult = enriched
                    userAnswers.clear()
                    isSubmitted = false
                },
                onFailure = { errorMessage = it.localizedMessage }
            )
        }
    }

    // Label helpers
    val scopeLabel = when {
        selectedScope == "book" -> stringResource(R.string.ai_scope_book_short)
        selectedScope.startsWith("range:") -> {
            val parts = selectedScope.split(":")
            val s = parts.getOrNull(1)?.toIntOrNull() ?: 1
            val e = parts.getOrNull(2)?.toIntOrNull() ?: s
            val sTitle = tocEntries.getOrNull(s - 1)?.label?.trim()
            val eTitle = tocEntries.getOrNull(e - 1)?.label?.trim()
            if (sTitle != null && eTitle != null) {
                if (s == e) sTitle.take(8) else "${sTitle.take(5)}~${eTitle.take(5)}"
            } else {
                stringResource(R.string.ai_scope_custom_format, s, e)
            }
        }
        else -> stringResource(R.string.ai_scope_chapter_short)
    }
    val diffShortLabel = when (difficulty) {
        "Basic" -> stringResource(R.string.ai_quiz_diff_basic_short)
        "Advanced" -> stringResource(R.string.ai_quiz_diff_advanced_short)
        else -> stringResource(R.string.ai_quiz_diff_intermediate_short)
    }
    val modeShortLabel = when (QuizRules.normalizeMode(feedbackMode)) {
        QuizRules.MODE_SUBMIT -> stringResource(R.string.ai_quiz_mode_submit_short)
        else -> stringResource(R.string.ai_quiz_mode_instant_short)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact single-line controls bar (height ~34dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Dropdown Capsules (Scrollable horizontally to prevent any wrapping or overflow)
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Scope Capsule: [ 当前章 ▾ ] / [ 全书 ▾ ]
                var scopeMenuExpanded by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .clickable { scopeMenuExpanded = true }
                            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = scopeLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = scopeMenuExpanded,
                        onDismissRequest = { scopeMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ai_scope_chapter), fontSize = 13.sp) },
                            onClick = {
                                selectedScope = "chapter"
                                repository.setLastQuizScope(bookId, "chapter")
                                scopeMenuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ai_scope_book), fontSize = 13.sp) },
                            onClick = {
                                selectedScope = "book"
                                repository.setLastQuizScope(bookId, "book")
                                scopeMenuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ai_scope_custom), fontSize = 13.sp) },
                            onClick = {
                                scopeMenuExpanded = false
                                val total = chapterIndices.size.coerceAtLeast(1)
                                if (selectedScope.startsWith("range:")) {
                                    val parts = selectedScope.split(":")
                                    val s = (parts.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, total)
                                    val e = (parts.getOrNull(2)?.toIntOrNull() ?: s).coerceIn(s, total)
                                    // range 存的是原目录 1-based 序号，需映射回过滤后列表位置
                                    val sPos = chapterIndices.indexOfFirst { it + 1 >= s }.coerceAtLeast(0)
                                    val ePos = chapterIndices.indexOfLast { it + 1 <= e }.let {
                                        if (it < 0) chapterIndices.lastIndex else it
                                    }
                                    selectedStartIndex = sPos.coerceIn(0, chapterIndices.lastIndex.coerceAtLeast(0))
                                    selectedEndIndex = ePos.coerceAtLeast(selectedStartIndex)
                                } else {
                                    val cur = chapterIndices.indexOfFirst { it >= chapterIndex }.let {
                                        if (it < 0) 0 else it
                                    }
                                    selectedStartIndex = cur.coerceIn(0, total - 1)
                                    selectedEndIndex = (cur + 4).coerceAtMost(total - 1)
                                }
                                showRangeDialog = true
                            }
                        )
                    }
                }

                // Question Count Capsule: [ 5 题 ▾ ]
                var countMenuExpanded by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .clickable { countMenuExpanded = true }
                            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.ai_quiz_count_format, questionCount),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = countMenuExpanded,
                        onDismissRequest = { countMenuExpanded = false }
                    ) {
                        listOf(3, 5, 10, 20, 30).forEach { cnt ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.ai_quiz_count_format, cnt),
                                        fontSize = 13.sp,
                                        fontWeight = if (questionCount == cnt) FontWeight.Bold else FontWeight.Normal,
                                        color = if (questionCount == cnt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    questionCount = cnt
                                    repository.setLastQuizCount(bookId, cnt)
                                    countMenuExpanded = false
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.ai_quiz_count_custom),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                countMenuExpanded = false
                                customCountText = questionCount.toString()
                                showCountDialog = true
                            }
                        )
                    }
                }

                // Difficulty Capsule: [ 进阶 ▾ ]
                var diffMenuExpanded by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .clickable { diffMenuExpanded = true }
                            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = diffShortLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = diffMenuExpanded,
                        onDismissRequest = { diffMenuExpanded = false }
                    ) {
                        listOf(
                            "Basic" to stringResource(R.string.ai_quiz_diff_basic),
                            "Intermediate" to stringResource(R.string.ai_quiz_diff_intermediate),
                            "Advanced" to stringResource(R.string.ai_quiz_diff_advanced)
                        ).forEach { (dKey, dLabel) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = dLabel,
                                        fontSize = 13.sp,
                                        fontWeight = if (difficulty == dKey) FontWeight.Bold else FontWeight.Normal,
                                        color = if (difficulty == dKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    difficulty = dKey
                                    repository.setLastQuizDifficulty(bookId, dKey)
                                    diffMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                // Mode Capsule: [ 即时反馈 ▾ ]
                var modeMenuExpanded by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .clickable { modeMenuExpanded = true }
                            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = modeShortLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = modeMenuExpanded,
                        onDismissRequest = { modeMenuExpanded = false }
                    ) {
                        listOf(
                            QuizRules.MODE_INSTANT to stringResource(R.string.ai_quiz_mode_instant),
                            QuizRules.MODE_SUBMIT to stringResource(R.string.ai_quiz_mode_submit)
                        ).forEach { (mKey, mLabel) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = mLabel,
                                        fontSize = 13.sp,
                                        fontWeight = if (feedbackMode == mKey) FontWeight.Bold else FontWeight.Normal,
                                        color = if (feedbackMode == mKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    feedbackMode = mKey
                                    repository.setQuizFeedbackMode(mKey)
                                    modeMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                // Interactive Quiz Entry Capsule: [ 💬 研讨定制 ] (挪至常规选项右侧，作为进阶选项)
                Surface(
                    color = if (isEink) Color.White else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .height(32.dp)
                        .clickable {
                            if (isPdfMode && onTriggerPdfRecreate != null) {
                                onTriggerPdfRecreate()
                            } else {
                                showInteractiveDialog = true
                            }
                        }
                        .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Psychology,
                            contentDescription = null,
                            tint = if (isEink) Color.Black else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.ai_quiz_interactive_entry),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Right side: ⚡已缓存 & 📤导出 & 🔄重新生成
            if (quizResult != null) {
                var exportMenuExpanded by remember { mutableStateOf(false) }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "⚡" + stringResource(R.string.ai_cached_short),
                        fontSize = 11.sp,
                        color = if (isEink) Color.Black else Color(0xFF10B981),
                        fontWeight = FontWeight.SemiBold
                    )

                    // Export Menu Dropdown
                    Box {
                        IconButton(
                            onClick = { exportMenuExpanded = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = stringResource(R.string.ai_quiz_export_title),
                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = exportMenuExpanded,
                            onDismissRequest = { exportMenuExpanded = false }
                        ) {
                            val questions = quizResult?.questions ?: emptyList()
                            
                            // 1. Export Blank Practice EPUB
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ai_quiz_export_blank_epub), fontSize = 13.sp) },
                                onClick = {
                                    exportMenuExpanded = false
                                    try {
                                        val file = QuizExporter.exportToEpub(context, bookTitle, chapterTitle, questions, withAnswers = false)
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_success, file.name), Toast.LENGTH_SHORT).show()
                                        QuizExporter.shareFile(context, file, "application/epub+zip", file.name)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
                                    }
                                }
                            )

                            // 2. Export Full Solutions EPUB
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ai_quiz_export_solutions_epub), fontSize = 13.sp) },
                                onClick = {
                                    exportMenuExpanded = false
                                    try {
                                        val file = QuizExporter.exportToEpub(context, bookTitle, chapterTitle, questions, withAnswers = true)
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_success, file.name), Toast.LENGTH_SHORT).show()
                                        QuizExporter.shareFile(context, file, "application/epub+zip", file.name)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
                                    }
                                }
                            )

                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                            // 3. Export Blank Practice PDF
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ai_quiz_export_blank_pdf), fontSize = 13.sp) },
                                onClick = {
                                    exportMenuExpanded = false
                                    try {
                                        val file = QuizExporter.exportToPdf(context, bookTitle, chapterTitle, questions, withAnswers = false)
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_success, file.name), Toast.LENGTH_SHORT).show()
                                        QuizExporter.shareFile(context, file, "application/pdf", file.name)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
                                    }
                                }
                            )

                            // 4. Export Full Solutions PDF
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ai_quiz_export_solutions_pdf), fontSize = 13.sp) },
                                onClick = {
                                    exportMenuExpanded = false
                                    try {
                                        val file = QuizExporter.exportToPdf(context, bookTitle, chapterTitle, questions, withAnswers = true)
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_success, file.name), Toast.LENGTH_SHORT).show()
                                        QuizExporter.shareFile(context, file, "application/pdf", file.name)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, context.getString(R.string.ai_quiz_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
                                    }
                                }
                            )
                        }
                    }

                    // 题目朗读全局开关：🔊 开 / 🔇 关
                    IconButton(
                        onClick = {
                            quizTtsEnabled = !quizTtsEnabled
                            repository.setQuizTtsEnabled(quizTtsEnabled)
                            if (!quizTtsEnabled) stopSpeaking()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = if (quizTtsEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                            contentDescription = stringResource(
                                if (quizTtsEnabled) R.string.ai_quiz_tts_on else R.string.ai_quiz_tts_off
                            ),
                            tint = when {
                                isEink -> Color.Black
                                quizTtsEnabled -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = { showClearCacheConfirmDialog = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.ai_quiz_clear_cache_btn),
                            tint = if (isEink) Color.Black else MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = { startGenerateQuiz() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.ai_regenerate_btn),
                            tint = if (isEink) Color.Black else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Content Area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            when {
                isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = if (isEink) Color.Black else MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.ai_generating),
                            fontSize = 14.sp,
                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                errorMessage != null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.ai_error_format, errorMessage ?: ""),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { startGenerateQuiz() },
                            colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                            else ButtonDefaults.buttonColors()
                        ) {
                            Text(stringResource(R.string.ai_regenerate_btn))
                        }
                    }
                }
                quizResult != null -> {
                    val result = quizResult!!
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 10.dp, bottom = 48.dp)
                    ) {
                        if (result.scope == "interactive") {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isEink) Color.White else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp)
                                        .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(12.dp)) else Modifier)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.Psychology,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = if (isEink) Color.Black else MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = stringResource(R.string.ai_quiz_interactive_tag),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.primary
                                            )
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TextButton(
                                                onClick = { rerollInteractiveQuiz() },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Text(stringResource(R.string.ai_quiz_interactive_refresh_batch), fontSize = 11.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    if (isPdfMode && onTriggerPdfRecreate != null) {
                                                        onTriggerPdfRecreate()
                                                    } else {
                                                        showInteractiveDialog = true
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Text(stringResource(R.string.ai_quiz_interactive_adjust_req), fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        items(result.questions) { question ->
                            QuizQuestionItem(
                                question = question,
                                selectedOption = userAnswers[question.id],
                                feedbackMode = feedbackMode,
                                isSubmitted = isSubmitted,
                                isEink = isEink,
                                textSizeSp = textSizeSp,
                                displayMode = displayMode,
                                ttsEnabled = quizTtsEnabled,
                                speakingKey = speakingKey,
                                onSpeak = { key, segments -> speak(key, segments) },
                                onSelectOption = { opt ->
                                    // 已提交 → 一律锁定；即时反馈模式 → 第一击即锁定（错了也不给改），
                                    // 但仍会当场亮出正确答案与解析。
                                    val alreadyAnswered = userAnswers[question.id] != null
                                    when {
                                        !QuizRules.canSelectOption(feedbackMode, isSubmitted, alreadyAnswered) ->
                                            if (!isSubmitted) Toast.makeText(context, lockedHint, Toast.LENGTH_SHORT).show()
                                        else -> {
                                            userAnswers[question.id] = opt
                                            repository.saveQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty, userAnswers.toMap())
                                            // 同步到「我的试卷」，列表里的「做到 x/y」实时准确
                                            activePaperId?.let { paperRepo.saveAnswers(it, userAnswers.toMap()) }
                                        }
                                    }
                                }
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                        }

                        // Submit button：完卷提交模式随时可点（未答完会提示）；
                        // 即时反馈模式做完最后一题才出现（答完再整体提交、记一次成绩）。
                        if (QuizRules.shouldShowSubmitButton(feedbackMode, isSubmitted, userAnswers.size, result.questions.size)) {
                            item {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { submitAll() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                                    else ButtonDefaults.buttonColors()
                                ) {
                                    Text(
                                        text = stringResource(R.string.ai_quiz_submit_btn),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Spacer(modifier = Modifier.height(36.dp))
                            }
                        }

                        // Score summary banner after submission + 错题追补智能出题
                        if (isSubmitted) {
                            item {
                                val correctCount = QuizRules.score(result.questions, userAnswers.toMap())
                                val percent = QuizRules.scorePercent(correctCount, result.questions.size)
                                val wrongCount = (result.questions.size - correctCount).coerceAtLeast(0)
                                var selectedRetestCount by remember(wrongCount) {
                                    mutableIntStateOf(if (wrongCount > 0) wrongCount else 5)
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isEink) Color.White else MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp)
                                        .then(if (isEink) Modifier.border(2.dp, Color.Black, RoundedCornerShape(12.dp)) else Modifier)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            text = stringResource(R.string.ai_quiz_score_summary, correctCount, result.questions.size, percent),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }

                                // 🎯 错题追补 / 新题挑战专属卡片
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    border = if (isEink) androidx.compose.foundation.BorderStroke(1.dp, Color.Black) else androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.ai_quiz_retest_count_label),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                                        )

                                        // 自由加减步进器与直接数字输入
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            FilledTonalIconButton(
                                                onClick = { if (selectedRetestCount > 1) selectedRetestCount-- },
                                                enabled = selectedRetestCount > 1,
                                                modifier = Modifier.size(40.dp),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(Icons.Default.Remove, contentDescription = null, modifier = Modifier.size(18.dp))
                                            }

                                            Surface(
                                                color = if (isEink) Color.White else MaterialTheme.colorScheme.surface,
                                                shape = RoundedCornerShape(10.dp),
                                                border = androidx.compose.foundation.BorderStroke(1.dp, if (isEink) Color.Black else MaterialTheme.colorScheme.outlineVariant),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(40.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    var isEditing by remember { mutableStateOf(false) }
                                                    var inputVal by remember(selectedRetestCount) { mutableStateOf(selectedRetestCount.toString()) }

                                                    if (isEditing) {
                                                        BasicTextField(
                                                            value = inputVal,
                                                            onValueChange = { s ->
                                                                val clean = s.filter { it.isDigit() }.take(2)
                                                                inputVal = clean
                                                                clean.toIntOrNull()?.let { n ->
                                                                    if (n in 1..30) selectedRetestCount = n
                                                                }
                                                            },
                                                            textStyle = androidx.compose.ui.text.TextStyle(
                                                                fontSize = 15.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                textAlign = TextAlign.Center,
                                                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                                                            ),
                                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                            modifier = Modifier.width(42.dp)
                                                        )
                                                    } else {
                                                        Text(
                                                            text = "$selectedRetestCount " + stringResource(R.string.ai_quiz_count_stepper_unit),
                                                            fontSize = 14.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface,
                                                            modifier = Modifier.clickable { isEditing = true }
                                                        )
                                                    }
                                                }
                                            }

                                            Button(
                                                onClick = { if (selectedRetestCount < 30) selectedRetestCount++ },
                                                enabled = selectedRetestCount < 30,
                                                modifier = Modifier.size(40.dp),
                                                shape = RoundedCornerShape(10.dp),
                                                contentPadding = PaddingValues(0.dp)
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                            }
                                        }

                                        // 智能快捷推荐胶囊行：包含错题数、1题、3题、5题、6题、10题
                                        val candidateCounts = remember(wrongCount) {
                                            val list = mutableListOf<Int>()
                                            if (wrongCount > 0) list.add(wrongCount)
                                            list.addAll(listOf(1, 3, 5, 6, 10))
                                            list.distinct().sorted()
                                        }

                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            candidateCounts.forEach { cnt ->
                                                val label = if (cnt == wrongCount && wrongCount > 0) {
                                                    stringResource(R.string.ai_quiz_retest_count_chip, cnt)
                                                } else {
                                                    stringResource(R.string.ai_quiz_count_format, cnt)
                                                }
                                                FilterChip(
                                                    selected = (selectedRetestCount == cnt),
                                                    onClick = { selectedRetestCount = cnt },
                                                    label = { Text(label, fontSize = 11.sp) }
                                                )
                                            }
                                        }

                                        Button(
                                            onClick = { generateRetestQuiz(selectedRetestCount) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(46.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                                            else ButtonDefaults.buttonColors()
                                        ) {
                                            Text(
                                                text = if (wrongCount > 0) {
                                                    stringResource(R.string.ai_quiz_retest_wrong_btn, selectedRetestCount)
                                                } else {
                                                    stringResource(R.string.ai_quiz_retest_perfect_btn, selectedRetestCount)
                                                },
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // 重做本卷：清空答案重新做同一套题（不重新生成）
                                OutlinedButton(
                                    onClick = {
                                        stopSpeaking()
                                        userAnswers.clear()
                                        isSubmitted = false
                                        repository.clearQuizDraft(bookId, chapterIndex, selectedScope, questionCount, difficulty)
                                        activePaperId?.let { paperRepo.resetForRetry(it) }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = if (isEink) ButtonDefaults.outlinedButtonColors(contentColor = Color.Black)
                                    else ButtonDefaults.outlinedButtonColors()
                                ) {
                                    Text(stringResource(R.string.ai_quiz_redo_btn))
                                }
                                Spacer(modifier = Modifier.height(36.dp))
                            }
                        }
                    }
                }
                else -> {
                    // Elegant Empty State Card
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            tonalElevation = if (isEink) 0.dp else 2.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 420.dp)
                                .then(
                                    if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp))
                                    else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                // Icon Circle
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .background(
                                            if (isEink) Color.Black else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                            RoundedCornerShape(32.dp)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Quiz,
                                        contentDescription = null,
                                        modifier = Modifier.size(32.dp),
                                        tint = if (isEink) Color.White else MaterialTheme.colorScheme.primary
                                    )
                                }

                                Spacer(modifier = Modifier.height(16.dp))

                                // Title
                                Text(
                                    text = stringResource(R.string.ai_quiz_card_title),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                // Description
                                Text(
                                    text = stringResource(R.string.ai_quiz_card_desc),
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    textAlign = TextAlign.Center,
                                    color = if (isEink) Color.DarkGray else MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(modifier = Modifier.height(20.dp))

                                // Configuration summary badges (2x2 layout to prevent horizontal compression)
                                val scopeText = scopeLabel
                                val countText = stringResource(R.string.ai_quiz_count_format, questionCount)
                                val row1 = listOf(scopeText, countText)
                                val row2 = listOf(diffShortLabel, modeShortLabel)

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(row1, row2).forEach { badgeRow ->
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            badgeRow.forEach { badge ->
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = if (isEink) Color.White else MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                                    modifier = Modifier.then(
                                                        if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(8.dp))
                                                        else Modifier.border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                                                    )
                                                ) {
                                                    Text(
                                                        text = badge,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(24.dp))

                                // Big Generate Button
                                Button(
                                    onClick = { startGenerateQuiz() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                                    else ButtonDefaults.buttonColors()
                                ) {
                                    Text(
                                        text = stringResource(R.string.ai_quiz_generate_btn),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                OutlinedButton(
                                    onClick = {
                                        if (isPdfMode && onTriggerPdfRecreate != null) {
                                            onTriggerPdfRecreate()
                                        } else {
                                            showInteractiveDialog = true
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = if (isEink) ButtonDefaults.outlinedButtonColors(contentColor = Color.Black)
                                    else ButtonDefaults.outlinedButtonColors()
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Psychology,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.ai_quiz_interactive_entry),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 自定义章节范围弹窗（方案 A：真实章节目录下拉选择器 + 首尾对齐实时文字预览卡片）
    if (showRangeDialog) {
        val total = chapterIndices.size.coerceAtLeast(1)
        var startMenuOpen by remember { mutableStateOf(false) }
        var endMenuOpen by remember { mutableStateOf(false) }

        val safeStartPos = selectedStartIndex.coerceIn(0, chapterIndices.lastIndex.coerceAtLeast(0))
        val safeEndPos = selectedEndIndex.coerceIn(safeStartPos, chapterIndices.lastIndex.coerceAtLeast(0))
        // 原目录 0-based 索引（range 与正文抽取仍按原目录顺序，保持旧逻辑不变）
        val startTocIndex = chapterIndices.getOrNull(safeStartPos) ?: safeStartPos
        val endTocIndex = chapterIndices.getOrNull(safeEndPos) ?: safeEndPos
        val startDisplay = TocLabelFormat.format(
            safeStartPos + 1,
            tocEntries.getOrNull(startTocIndex)?.label ?: "Chapter ${startTocIndex + 1}"
        )
        val endDisplay = TocLabelFormat.format(
            safeEndPos + 1,
            tocEntries.getOrNull(endTocIndex)?.label ?: "Chapter ${endTocIndex + 1}"
        )
        val selectedCount = (safeEndPos - safeStartPos + 1).coerceAtLeast(1)

        var previewStartSnippet by remember { mutableStateOf("") }
        var previewEndSnippet by remember { mutableStateOf("") }

        LaunchedEffect(startTocIndex, bookId) {
            previewStartSnippet = BookTextExtractor.extractChapterPreviewSnippet(
                repository = bookRepository,
                bookId = bookId,
                chapterIndex0Based = startTocIndex,
                takeEnd = false
            )
        }

        LaunchedEffect(endTocIndex, bookId) {
            previewEndSnippet = BookTextExtractor.extractChapterPreviewSnippet(
                repository = bookRepository,
                bookId = bookId,
                chapterIndex0Based = endTocIndex,
                takeEnd = true
            )
        }

        AlertDialog(
            onDismissRequest = { showRangeDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.ai_quiz_range_dialog_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = stringResource(R.string.ai_quiz_range_select_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // 起始章节选择
                    Column {
                        Text(
                            text = stringResource(R.string.ai_quiz_range_start_label),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .clickable { startMenuOpen = true }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = startDisplay,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ArrowDropDown,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = startMenuOpen,
                                onDismissRequest = { startMenuOpen = false },
                                modifier = Modifier
                                    .fillMaxWidth(0.85f)
                                    .heightIn(max = 280.dp)
                            ) {
                                chapterIndices.forEachIndexed { pos, origIdx ->
                                    val entry = tocEntries.getOrNull(origIdx) ?: return@forEachIndexed
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = TocLabelFormat.format(pos + 1, entry.label),
                                                fontSize = 13.sp,
                                                fontWeight = if (pos == safeStartPos) FontWeight.Bold else FontWeight.Normal,
                                                color = if (pos == safeStartPos) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                        },
                                        onClick = {
                                            selectedStartIndex = pos
                                            if (selectedEndIndex < pos) {
                                                selectedEndIndex = pos
                                            }
                                            startMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // 结束章节选择
                    Column {
                        Text(
                            text = stringResource(R.string.ai_quiz_range_end_label),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .clickable { endMenuOpen = true }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = endDisplay,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ArrowDropDown,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = endMenuOpen,
                                onDismissRequest = { endMenuOpen = false },
                                modifier = Modifier
                                    .fillMaxWidth(0.85f)
                                    .heightIn(max = 280.dp)
                            ) {
                                chapterIndices.forEachIndexed { pos, origIdx ->
                                    val entry = tocEntries.getOrNull(origIdx) ?: return@forEachIndexed
                                    val isAvailable = pos >= safeStartPos
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = TocLabelFormat.format(pos + 1, entry.label),
                                                fontSize = 13.sp,
                                                fontWeight = if (pos == safeEndPos) FontWeight.Bold else FontWeight.Normal,
                                                color = when {
                                                    pos == safeEndPos -> MaterialTheme.colorScheme.primary
                                                    !isAvailable -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                }
                                            )
                                        },
                                        onClick = {
                                            selectedEndIndex = pos
                                            if (selectedStartIndex > pos) {
                                                selectedStartIndex = pos
                                            }
                                            endMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // 范围概要指示
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                R.string.ai_quiz_range_scope_summary,
                                selectedCount,
                                startDisplay.take(10),
                                endDisplay.take(10)
                            ),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }

                    // ── 所选范围首尾对齐实时文字预览卡片（恢复经典反馈）──
                    if (previewStartSnippet.isNotBlank() || previewEndSnippet.isNotBlank()) {
                        Surface(
                            color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(10.dp),
                            border = if (isEink) androidx.compose.foundation.BorderStroke(1.dp, Color.Black) else androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = stringResource(R.string.ai_quiz_preview_header),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isEink) Color.Black else MaterialTheme.colorScheme.primary
                                )
                                if (previewStartSnippet.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.ai_quiz_preview_start, previewStartSnippet),
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                if (previewEndSnippet.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.ai_quiz_preview_end, previewEndSnippet),
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (selectedStartIndex <= selectedEndIndex) {
                            val s = (chapterIndices.getOrNull(selectedStartIndex) ?: selectedStartIndex) + 1
                            val e = (chapterIndices.getOrNull(selectedEndIndex) ?: selectedEndIndex) + 1
                            val newScope = "range:$s:$e"
                            selectedScope = newScope
                            repository.setLastQuizScope(bookId, newScope)
                            showRangeDialog = false
                        } else {
                            Toast.makeText(context, invalidRangeMsg, Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRangeDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // 自定义出题数量弹窗
    if (showCountDialog) {
        AlertDialog(
            onDismissRequest = { showCountDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.ai_quiz_count_dialog_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    OutlinedTextField(
                        value = customCountText,
                        onValueChange = { customCountText = it.filter { ch -> ch.isDigit() } },
                        label = { Text(stringResource(R.string.ai_quiz_count_dialog_hint)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cnt = customCountText.toIntOrNull()
                        if (cnt != null && cnt in 1..50) {
                            questionCount = cnt
                            repository.setLastQuizCount(bookId, cnt)
                            showCountDialog = false
                        } else {
                            Toast.makeText(context, context.getString(R.string.ai_quiz_count_dialog_hint), Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCountDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showInteractiveDialog) {
        InteractiveQuizDialog(
            bookId = bookId,
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            fullChapterText = chapterText,
            paragraphs = paragraphs,
            currentParagraphIndex = currentParagraphIndex,
            selectedText = selectedText,
            config = config,
            isEink = isEink,
            initialDifficulty = difficulty,
            initialCount = questionCount,
            initialInsight = if (quizResult?.scope == "interactive" && quizResult?.interactiveKeyPoints?.isNotEmpty() == true) {
                StudyInsightResult(
                    summary = quizResult?.interactiveSummary ?: "",
                    keyPoints = quizResult?.interactiveKeyPoints ?: emptyList()
                )
            } else null,
            avoidQuestions = quizResult?.questions?.map { it.questionOriginal } ?: emptyList(),
            onDismiss = { showInteractiveDialog = false },
            onQuizGenerated = { enriched ->
                repository.saveQuiz(enriched)
                archiveToPapers(enriched, buildPaperLabel(enriched.scope))
                quizResult = enriched
                userAnswers.clear()
                isSubmitted = false
                showInteractiveDialog = false
            }
        )
    }

    // 清空缓存确认弹窗
    if (showClearCacheConfirmDialog) {
        val clearSuccessMsg = stringResource(R.string.ai_quiz_clear_cache_success)
        AlertDialog(
            onDismissRequest = { showClearCacheConfirmDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.ai_quiz_clear_cache_dialog_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.ai_quiz_clear_cache_dialog_msg),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        stopSpeaking()
                        repository.clearQuiz(bookId, chapterIndex, selectedScope, questionCount, difficulty)
                        quizResult = null
                        userAnswers.clear()
                        isSubmitted = false
                        showClearCacheConfirmDialog = false
                        Toast.makeText(context, clearSuccessMsg, Toast.LENGTH_SHORT).show()
                    },
                    colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                    else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheConfirmDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
internal fun QuizQuestionItem(
    question: QuizQuestion,
    selectedOption: String?,
    feedbackMode: String,
    isSubmitted: Boolean,
    isEink: Boolean,
    textSizeSp: Float,
    displayMode: String,
    ttsEnabled: Boolean,
    speakingKey: String?,
    onSpeak: (String, List<String>) -> Unit,
    onSelectOption: (String) -> Unit
) {
    val showFeedback = (QuizRules.normalizeMode(feedbackMode) == QuizRules.MODE_INSTANT && selectedOption != null) ||
        (QuizRules.normalizeMode(feedbackMode) == QuizRules.MODE_SUBMIT && isSubmitted)

    val showOrig = displayMode == "bilingual" || displayMode == "orig" || question.questionTranslation.isBlank()
    val showTrans = (displayMode == "bilingual" || displayMode == "target") && question.questionTranslation.isNotBlank()

    // 朗读内容严格跟随屏幕上显示的内容（屏幕上没显示的就不念）
    val questionSegments = buildList {
        if (showOrig && question.questionOriginal.isNotBlank()) add(question.questionOriginal)
        if (showTrans && question.questionTranslation.isNotBlank()) add(question.questionTranslation)
    }
    val questionKey = "q${question.id}"
    val questionReadLabel = stringResource(R.string.ai_tts_read_question)
    val optionReadLabel = stringResource(R.string.ai_tts_read_option)
    val analysisReadLabel = stringResource(R.string.ai_tts_read_analysis)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isEink) Color.White else MaterialTheme.colorScheme.surface,
        shadowElevation = if (isEink) 0.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(12.dp)) else Modifier)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Question Title (Orig + Trans based on displayMode) + 题目朗读
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    if (showOrig) {
                        Text(
                            text = "${question.id}. ${question.questionOriginal}",
                            fontSize = (textSizeSp).sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (showTrans) {
                        if (showOrig) Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (!showOrig) "${question.id}. ${question.questionTranslation}" else question.questionTranslation,
                            fontSize = (if (!showOrig) textSizeSp else textSizeSp * 0.9f).sp,
                            fontWeight = if (!showOrig) FontWeight.Bold else FontWeight.Normal,
                            color = if (isEink) (if (!showOrig) Color.Black else Color.DarkGray) else (if (!showOrig) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                    }
                }
                QuizSpeakerButton(
                    isPlaying = speakingKey == questionKey,
                    isEink = isEink,
                    ttsEnabled = ttsEnabled,
                    contentDescription = questionReadLabel,
                    onClick = { onSpeak(questionKey, questionSegments) }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Options
            question.options.forEach { opt ->
                val optPrefix = opt.take(1).uppercase()
                val isSelected = (selectedOption == optPrefix)
                val isCorrect = question.correctAnswer.startsWith(optPrefix, ignoreCase = true)

                val optBorderColor = when {
                    isEink && isSelected -> Color.Black
                    isEink -> Color.Gray
                    showFeedback && isCorrect -> Color(0xFF10B981)
                    showFeedback && isSelected && !isCorrect -> Color(0xFFEF4444)
                    isSelected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.outlineVariant
                }

                val optBgColor = when {
                    isEink -> Color.White
                    showFeedback && isCorrect -> Color(0xFF10B981).copy(alpha = 0.1f)
                    showFeedback && isSelected && !isCorrect -> Color(0xFFEF4444).copy(alpha = 0.1f)
                    isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    else -> Color.Transparent
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = optBgColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .border(if (isSelected || (showFeedback && isCorrect)) 2.dp else 1.dp, optBorderColor, RoundedCornerShape(8.dp))
                        .clickable { onSelectOption(optPrefix) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Radio / Check indicator
                        val indicatorText = when {
                            showFeedback && isCorrect -> "✓"
                            showFeedback && isSelected && !isCorrect -> "✗"
                            isSelected -> if (isEink) "●" else "●"
                            else -> if (isEink) "○" else "○"
                        }
                        Text(
                            text = indicatorText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                isEink -> Color.Black
                                showFeedback && isCorrect -> Color(0xFF10B981)
                                showFeedback && isSelected && !isCorrect -> Color(0xFFEF4444)
                                else -> MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.width(22.dp)
                        )

                        Text(
                            text = opt,
                            modifier = Modifier.weight(1f),
                            fontSize = (textSizeSp * 0.95f).sp,
                            color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                        )

                        // 该选项单独朗读（内层按钮自己吃掉点击，不会误选答案）
                        QuizSpeakerButton(
                            isPlaying = speakingKey == "${questionKey}_$optPrefix",
                            isEink = isEink,
                            ttsEnabled = ttsEnabled,
                            contentDescription = optionReadLabel,
                            onClick = {
                                onSpeak(
                                    "${questionKey}_$optPrefix",
                                    listOf(opt.replace(Regex("^\\s*[A-Za-z][.、．:：)]\\s*"), ""))
                                )
                            }
                        )
                    }
                }
            }

            // Explanation & Feedback
            if (showFeedback && (question.analysisOriginal.isNotBlank() || question.analysisTranslation.isNotBlank())) {
                val showAnalysisOrig = displayMode == "bilingual" || displayMode == "orig" || question.analysisTranslation.isBlank()
                val showAnalysisTrans = (displayMode == "bilingual" || displayMode == "target") && question.analysisTranslation.isNotBlank()
                val analysisSegments = buildList {
                    if (showAnalysisOrig && question.analysisOriginal.isNotBlank()) add(question.analysisOriginal)
                    if (showAnalysisTrans && question.analysisTranslation.isNotBlank()) add(question.analysisTranslation)
                }
                val analysisKey = "a${question.id}"

                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(8.dp)) else Modifier)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.ai_quiz_analysis_title),
                                modifier = Modifier.weight(1f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.primary
                            )
                            QuizSpeakerButton(
                                isPlaying = speakingKey == analysisKey,
                                isEink = isEink,
                                ttsEnabled = ttsEnabled,
                                contentDescription = analysisReadLabel,
                                onClick = { onSpeak(analysisKey, analysisSegments) }
                            )
                        }
                        if (showAnalysisOrig && question.analysisOriginal.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = question.analysisOriginal,
                                fontSize = (textSizeSp * 0.9f).sp,
                                color = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (showAnalysisTrans && question.analysisTranslation.isNotBlank()) {
                            Spacer(modifier = Modifier.height(if (showAnalysisOrig) 2.dp else 4.dp))
                            Text(
                                text = question.analysisTranslation,
                                fontSize = (if (!showAnalysisOrig) textSizeSp * 0.9f else textSizeSp * 0.85f).sp,
                                color = if (isEink) Color.DarkGray else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 小喇叭按钮：正常=朗读，正在朗读时变成停止，再点一下即停。 */
@Composable
private fun QuizSpeakerButton(
    isPlaying: Boolean,
    isEink: Boolean,
    ttsEnabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit
) {
    if (!ttsEnabled) return  // 朗读关闭时隐藏啦唄按钮，不占位
    IconButton(onClick = onClick, modifier = Modifier.size(30.dp)) {
        Icon(
            imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.VolumeUp,
            contentDescription = contentDescription,
            tint = when {
                isEink -> Color.Black
                isPlaying -> Color(0xFFEF4444)
                else -> MaterialTheme.colorScheme.primary
            },
            modifier = Modifier.size(17.dp)
        )
    }
}
