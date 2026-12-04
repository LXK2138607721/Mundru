package com.lumina.cleaner

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.lumina.cleaner.core.model.MonthBucket
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.ui.deck.DeckSessionState
import java.util.concurrent.ConcurrentHashMap

enum class ActiveScreen {
    MAIN,
    SETTINGS,
    RECYCLE_BIN
}

internal class DeckSessionViewModel : ViewModel() {
    var session by mutableStateOf(DeckSessionState())
    var mode by mutableStateOf(SamplingMode.RANDOM_WALK)
    var album by mutableStateOf<String?>(null)
    var month by mutableStateOf<MonthBucket?>(null)
    var screen by mutableStateOf(ActiveScreen.MAIN)
    val failedHashVersions = ConcurrentHashMap<Long, Long>()
}
