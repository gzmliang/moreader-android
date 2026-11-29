package com.moyue.ai.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.moyue.ai.data.AiCacheRepository
import com.moyue.ai.data.QuizPaperRepository
import com.moyue.ai.model.QuizPaper
import com.moyue.app.data.models.ReaderTheme

/**
 * 「我的试卷」独立页面 —— 从书架主菜单进入（与 AI 伴读里的 📚 按钮同一份数据）。
 *
 * 与 AiReadingScreen 内的叠加层共用 QuizPaperListScreen / QuizPaperRunScreen，
 * 保证两处入口看到的卷子、进度、成绩完全一致。
 */
@Composable
fun QuizPapersStandaloneScreen(
    onBack: () -> Unit,
    readerTheme: ReaderTheme = ReaderTheme.LIGHT
) {
    val context = LocalContext.current
    val paperRepo = remember { QuizPaperRepository(context) }
    val cacheRepo = remember { AiCacheRepository(context) }

    // 墨水屏 / 暗色主题跟随 App 设置（与阅读器保持一致的观感）
    val einkRequested = cacheRepo.isEinkMode()
    val isEink = einkRequested && !readerTheme.isDark
    val textSizeSp = remember { cacheRepo.getSummaryTextSize() }
    val displayMode = remember { cacheRepo.getLanguageDisplayMode() }

    var runningPaper by remember { mutableStateOf<QuizPaper?>(null) }

    AiThemeScope(readerTheme.isDark, readerTheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = if (isEink) Color.White else MaterialTheme.colorScheme.background
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
            ) {
                val paper = runningPaper
                if (paper == null) {
                    QuizPaperListScreen(
                        repository = paperRepo,
                        isEink = isEink,
                        textSizeSp = textSizeSp,
                        onBack = onBack,
                        onOpenPaper = { runningPaper = it }
                    )
                } else {
                    QuizPaperRunScreen(
                        paper = paper,
                        repository = paperRepo,
                        isEink = isEink,
                        textSizeSp = textSizeSp,
                        displayMode = displayMode,
                        feedbackMode = cacheRepo.getQuizFeedbackMode(),
                        ttsEnabled = cacheRepo.getQuizTtsEnabled(),
                        edgeEndpoint = "",
                        edgeVoice = "zh-CN-XiaoxiaoNeural",
                        onBack = { runningPaper = null }
                    )
                }
            }
        }
    }
}
