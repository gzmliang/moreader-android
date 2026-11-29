package com.moyue.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moyue.ai.data.QuizPaperRepository
import com.moyue.ai.model.QuizPaper
import com.moyue.app.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「我的试卷」列表页 —— 全 App 共享，任何书里点进来看到的都是全部卷子。
 */
@Composable
fun QuizPaperListScreen(
    repository: QuizPaperRepository,
    isEink: Boolean,
    textSizeSp: Float,
    onBack: () -> Unit,
    onOpenPaper: (QuizPaper) -> Unit
) {
    // 数据来自仓库的全局状态流：任何地方（阅读器答题、独立页面、本页删除）改动都会即时反映到这里
    val papers by remember { repository.observeAll() }
        .collectAsStateWithLifecycle(initialValue = repository.listAllWithProgress())
    var filterBook by remember { mutableStateOf<String?>(null) }
    var filterUnfinishedOnly by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<QuizPaper?>(null) }

    val dateFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    val books = remember(papers) { papers.map { it.bookId to it.bookTitle }.distinct() }
    val shown = papers.filter { p ->
        (filterBook == null || p.bookId == filterBook) &&
            (!filterUnfinishedOnly || p.status != 2)
    }

    val surfaceColor = if (isEink) Color.White else MaterialTheme.colorScheme.surface
    val onSurface = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
    val subtle = if (isEink) Color.DarkGray else MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (isEink) Color.Black else MaterialTheme.colorScheme.primary

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isEink) Color.White else MaterialTheme.colorScheme.background)
    ) {
        // ── 顶栏 ──
        Surface(
            color = surfaceColor,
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
                        text = stringResource(R.string.ai_papers_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = onSurface
                    )
                    Text(
                        text = stringResource(R.string.ai_papers_count, papers.size),
                        fontSize = 11.sp,
                        color = subtle
                    )
                }
            }
        }

        // ── 筛选行 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = filterBook == null && !filterUnfinishedOnly,
                onClick = { filterBook = null; filterUnfinishedOnly = false },
                label = { Text(stringResource(R.string.ai_papers_filter_all), fontSize = 12.sp) },
                isEink = isEink
            )
            FilterChip(
                selected = filterUnfinishedOnly,
                onClick = { filterUnfinishedOnly = !filterUnfinishedOnly },
                label = { Text(stringResource(R.string.ai_papers_filter_unfinished), fontSize = 12.sp) },
                isEink = isEink
            )
            books.forEach { (id, title) ->
                FilterChip(
                    selected = filterBook == id,
                    onClick = { filterBook = if (filterBook == id) null else id },
                    label = {
                        Text(
                            text = title,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp)
                        )
                    },
                    isEink = isEink
                )
            }
        }

        // ── 列表 ──
        if (shown.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.ai_papers_empty),
                    fontSize = (textSizeSp * 0.9f).sp,
                    color = subtle,
                    modifier = Modifier.padding(32.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(shown, key = { it.id }) { paper ->
                    QuizPaperCard(
                        paper = paper,
                        dateFormat = dateFormat,
                        isEink = isEink,
                        textSizeSp = textSizeSp,
                        onOpen = { onOpenPaper(paper) },
                        onDelete = { deleteTarget = paper }
                    )
                }
                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    // ── 删除确认 ──
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = {
                Text(
                    text = stringResource(R.string.ai_papers_delete_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.ai_papers_delete_msg, target.scopeLabel),
                    fontSize = 14.sp,
                    color = subtle
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        repository.delete(target.id)
                        deleteTarget = null
                    },
                    colors = if (isEink) ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                    else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.cancel), color = accent)
                }
            }
        )
    }
}

@Composable
private fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    isEink: Boolean
) {
    val bg = when {
        isEink && selected -> Color.Black
        isEink -> Color.White
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
    }
    val fg = when {
        isEink && selected -> Color.White
        isEink -> Color.Black
        selected -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .clickable { onClick() }
            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier)
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            CompositionLocalProvider(LocalContentColor provides fg) {
                label()
            }
        }
    }
}

@Composable
private fun QuizPaperCard(
    paper: QuizPaper,
    dateFormat: SimpleDateFormat,
    isEink: Boolean,
    textSizeSp: Float,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val onSurface = if (isEink) Color.Black else MaterialTheme.colorScheme.onSurface
    val subtle = if (isEink) Color.DarkGray else MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (isEink) Color.Black else MaterialTheme.colorScheme.primary

    val statusText = when {
        paper.status == 2 -> {
            val a = paper.lastAttempt
            if (a != null) stringResource(R.string.ai_papers_status_done, a.score, a.total)
            else stringResource(R.string.ai_papers_status_done_short)
        }
        paper.status == 1 -> stringResource(R.string.ai_papers_status_doing, paper.answeredCount, paper.totalCount)
        // 重做中但做过（历史成绩还在）：显示上次成绩，避免「做过却显示未做」的错觉
        paper.hasHistory -> {
            val a = paper.lastAttempt
            if (a != null) stringResource(R.string.ai_papers_status_last, a.score, a.total)
            else stringResource(R.string.ai_papers_status_todo)
        }
        else -> stringResource(R.string.ai_papers_status_todo)
    }
    val statusColor = when {
        paper.status == 2 -> if (isEink) Color.Black else Color(0xFF10B981)
        paper.status == 1 -> if (isEink) Color.Black else Color(0xFFF59E0B)
        paper.hasHistory -> subtle
        else -> subtle
    }

    val diffLabel = when (paper.difficulty) {
        "Basic" -> stringResource(R.string.ai_quiz_diff_basic_short)
        "Advanced" -> stringResource(R.string.ai_quiz_diff_advanced_short)
        else -> stringResource(R.string.ai_quiz_diff_intermediate_short)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isEink) Color.White else MaterialTheme.colorScheme.surface,
        shadowElevation = if (isEink) 0.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isEink) Modifier.border(1.dp, Color.Black, RoundedCornerShape(10.dp)) else Modifier)
            .clickable { onOpen() }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = paper.bookTitle,
                        fontSize = (textSizeSp * 0.95f).sp,
                        fontWeight = FontWeight.Bold,
                        color = onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = paper.scopeLabel.ifBlank { paper.chapterTitle },
                        fontSize = (textSizeSp * 0.85f).sp,
                        color = subtle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.ai_papers_delete_title),
                        tint = subtle,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${paper.totalCount} 题 · $diffLabel · ${dateFormat.format(Date(paper.createdAt))}",
                    fontSize = 11.sp,
                    color = subtle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    maxLines = 1
                )
            }

            if (paper.attempts.size > 1) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.ai_papers_attempts_count, paper.attempts.size),
                    fontSize = 10.sp,
                    color = accent
                )
            }
        }
    }
}
