package com.moyue.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moyue.ai.data.QuizPaperRepository
import com.moyue.ai.model.QuizAttempt
import com.moyue.ai.model.QuizPaper
import com.moyue.ai.model.QuizRules
import com.moyue.ai.ui.components.QuizQuestionItem
import com.moyue.app.R
import com.moyue.app.tts.SegmentTtsPlayer

/**
 * 「我的试卷」答题页 —— 打开一份已保存的卷子做题 / 重做 / 看历史成绩。
 *
 * 与 QuizTabContent 的答题界面同源（复用 QuizQuestionItem），
 * 区别是：作答按卷子 id 独立持久化，关掉再进来能续上；重做不覆盖历史成绩。
 */
@Composable
fun QuizPaperRunScreen(
    paper: QuizPaper,
    repository: QuizPaperRepository,
    isEink: Boolean,
    textSizeSp: Float,
    displayMode: String,
    feedbackMode: String,
    ttsEnabled: Boolean,
    edgeEndpoint: String,
    edgeVoice: String,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current

    var current by remember { mutableStateOf(paper) }
    val userAnswers = remember(paper.id) {
        mutableStateMapOf<Int, String>().apply {
            // 以独立进度键为准；为空时回落到卷子自身记录的作答
            val live = repository.loadAnswers(paper.id)
            putAll(if (live.isNotEmpty()) live else paper.answers)
        }
    }
    var isSubmitted by remember(paper.id) { mutableStateOf(paper.submitted) }
    var speakingKey by remember { mutableStateOf<String?>(null) }
    val ttsPlayer = remember(edgeEndpoint, edgeVoice) { SegmentTtsPlayer(edgeEndpoint, edgeVoice) }

    DisposableEffect(Unit) {
        onDispose { ttsPlayer.stop() }
    }

    fun stopSpeaking() {
        ttsPlayer.stop()
        speakingKey = null
    }

    val onSurface = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
    val subtle = if (isEink) Color.DarkGray else MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (isEink) Color.Black else MaterialTheme.colorScheme.primary

    fun submit() {
        if (isSubmitted) return
        val qs = current.questions
        if (qs.isEmpty()) return
        if (!QuizRules.canSubmit(userAnswers.size, qs.size)) {
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.ai_quiz_unanswered_warning),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val correct = QuizRules.score(qs, userAnswers.toMap())
        stopSpeaking()
        isSubmitted = true
        val attempt = QuizAttempt(
            score = correct,
            total = qs.size,
            answers = userAnswers.toMap()
        )
        repository.recordAttempt(current.id, attempt)
        repository.saveAnswers(current.id, userAnswers.toMap())
        current = repository.get(current.id) ?: current
    }

    fun retry() {
        stopSpeaking()
        userAnswers.clear()
        isSubmitted = false
        repository.resetForRetry(current.id)
        current = repository.get(current.id) ?: current
    }

    val diffLabel = when (current.difficulty) {
        "Basic" -> stringResource(R.string.ai_quiz_diff_basic_short)
        "Advanced" -> stringResource(R.string.ai_quiz_diff_advanced_short)
        else -> stringResource(R.string.ai_quiz_diff_intermediate_short)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isEink) Color.White else MaterialTheme.colorScheme.background)
    ) {
        // ── 顶栏 ──
        Surface(
            color = if (isEink) Color.White else MaterialTheme.colorScheme.surface,
            shadowElevation = if (isEink) 0.dp else 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isEink) Modifier.border(1.dp, Color.Black) else Modifier)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = onSurface
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = current.bookTitle,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = onSurface
                    )
                    Text(
                        text = "${current.scopeLabel.ifBlank { current.chapterTitle }} · ${current.totalCount} 题 · $diffLabel",
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = subtle
                    )
                }
                if (isSubmitted) {
                    IconButton(onClick = { retry() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.ai_quiz_redo_btn),
                            tint = accent
                        )
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ── 成绩 / 进度条 ──
            item {
                val percent = if (isSubmitted) {
                    val a = current.lastAttempt
                    if (a != null && a.total > 0) (a.score * 100) / a.total else 0
                } else 0
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isEink) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(10.dp)) else Modifier)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isSubmitted) {
                            val a = current.lastAttempt
                            Text(
                                text = stringResource(
                                    R.string.ai_quiz_score_summary,
                                    a?.score ?: 0,
                                    a?.total ?: current.totalCount,
                                    percent
                                ),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (percent >= 80) (if (isEink) Color.Black else Color(0xFF10B981)) else accent
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    R.string.ai_papers_progress,
                                    userAnswers.size,
                                    current.totalCount
                                ),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = onSurface
                            )
                        }
                        if (current.attempts.size > 1) {
                            Text(
                                text = stringResource(R.string.ai_papers_attempts_count, current.attempts.size),
                                fontSize = 11.sp,
                                color = subtle
                            )
                        }
                    }
                }
            }

            // ── 题目列表 ──
            items(current.questions, key = { it.id }) { q ->
                QuizQuestionItem(
                    question = q,
                    selectedOption = userAnswers[q.id],
                    feedbackMode = feedbackMode,
                    isSubmitted = isSubmitted,
                    isEink = isEink,
                    textSizeSp = textSizeSp,
                    displayMode = displayMode,
                    ttsEnabled = ttsEnabled,
                    speakingKey = speakingKey,
                    onSpeak = { key, segments ->
                        speakingKey = key
                        ttsPlayer.speak(
                            segments,
                            onDone = { speakingKey = null },
                            onError = { speakingKey = null }
                        )
                    },
                    onSelectOption = { opt ->
                        if (QuizRules.canSelectOption(feedbackMode, isSubmitted, userAnswers.containsKey(q.id))) {
                            userAnswers[q.id] = opt
                            if (!isSubmitted) {
                                repository.saveAnswers(current.id, userAnswers.toMap())
                            }
                        }
                    }
                )
            }

            // ── 底部按钮 ──
            item {
                Spacer(modifier = Modifier.height(6.dp))
                if (!isSubmitted) {
                    Button(
                        onClick = { submit() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                        else ButtonDefaults.buttonColors()
                    ) {
                        Text(
                            text = stringResource(R.string.ai_quiz_submit_btn),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { retry() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = if (isEink) ButtonDefaults.outlinedButtonColors(contentColor = Color.Black)
                        else ButtonDefaults.outlinedButtonColors()
                    ) {
                        Text(
                            text = stringResource(R.string.ai_quiz_redo_btn),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}
