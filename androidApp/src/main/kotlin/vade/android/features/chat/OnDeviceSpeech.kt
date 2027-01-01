package vade.android.features.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.tokens.VadeDesign
import vade.ui.chat.ChatState
import vade.ui.platform.Preferences

/** Final results can arrive BEFORE release. Never commit partial text or a cancelled hold. */
internal class Dictation {
    var held by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var preview by mutableStateOf("")
        private set
    private var final: String? = null

    fun begin() {
        end()
        held = true
        busy = true
    }
    fun partial(value: String) {
        if (busy && final == null) preview = value
    }
    fun result(text: String): String? {
        if (!busy || final != null) return null
        preview = text
        final = text
        return if (!held) text.also { end() } else null
    }
    fun release(): String? {
        held = false
        return final?.also { end() }
    }
    fun end() {
        held = false
        busy = false
        final = null
        preview = ""
    }
}

/** Never fall back to ACTION_RECOGNIZE_SPEECH or createSpeechRecognizer: those can
 * stream audio to a network service even when EXTRA_PREFER_OFFLINE was requested. */
@Composable
internal fun rememberSpeechAction(chat: ChatState, field: FocusRequester): (() -> Unit)? {
    val context = LocalContext.current
    val available = remember(context) {
        Build.VERSION.SDK_INT >= 31 &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
    }
    if (!available) return null
    var explain by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    vade.ui.navigation.GuardInboundRoute { requesting }
    var open by remember { mutableStateOf(false) }
    fun keyboard(reason: String) {
        Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
        runCatching { field.requestFocus() }
    }
    val requested = "android.voicePermissionRequested"
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requesting = false
        if (granted) open = true
        else keyboard("未授权麦克风，已切回键盘。可在系统设置中开启。")
    }
    if (explain) ChatDialog(
        title = "使用本机语音输入？", dismiss = { explain = false },
        body = { Text("仅在你录音时使用麦克风。由系统在设备上转写，音频不会传给 Vade，文字只会填入草稿。") },
        actions = {
            ChatButton("取消") { explain = false }
            ChatButton("继续", primary = true) {
                explain = false
                Preferences.write(requested, "yes")
                requesting = true
                runCatching { permission.launch(Manifest.permission.RECORD_AUDIO) }.onFailure {
                    requesting = false
                    keyboard("无法请求麦克风权限，请使用键盘。")
                }
            }
        },
    )
    if (open) VoiceSheet(
        dismiss = { open = false },
        done = { text ->
            open = false
            if (text.isNotBlank() && !chat.isDisposed && chat.currentInput == null && chat.editingId == null)
                chat.updateDraft(chat.draft + text)
            runCatching { field.requestFocus() }
        },
        unavailable = { open = false; keyboard("本机转写暂不可用，请使用键盘。") },
    )
    return {
        when {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> open = true
            Preferences.read(requested) == "yes" -> keyboard("请在系统设置中开启麦克风权限，或继续使用键盘。")
            else -> explain = true
        }
    }
}

@Composable
private fun VoiceSheet(dismiss: () -> Unit, done: (String) -> Unit, unavailable: () -> Unit) {
    val t = VadeDesign.tokens
    val context = LocalContext.current
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    val state = remember { Dictation() }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    fun discard() {
        val prior = recognizer
        recognizer = null
        state.end()
        runCatching { prior?.cancel() }
        runCatching { prior?.destroy() }
    }
    fun fail() { discard(); unavailable() }
    fun finish(text: String) { discard(); if (text.isBlank()) unavailable() else done(text) }
    fun release() {
        if (!state.held) return
        val text = state.release()
        if (text != null) finish(text)
        else runCatching { recognizer?.stopListening() }.onFailure { fail() }
    }
    fun begin() {
        if (state.busy || Build.VERSION.SDK_INT < 31) return
        runCatching {
            // The locally installed engine is required, not merely preferred.
            val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = engine
            state.begin()
            engine.setRecognitionListener(object : RecognitionListener {
                private fun topResult(data: Bundle?): String =
                    data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onError(error: Int) {
                    if (recognizer === engine) fail()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (recognizer === engine) state.partial(topResult(partialResults))
                }
                override fun onResults(results: Bundle?) {
                    if (recognizer === engine) state.result(topResult(results))?.let { finish(it) }
                }
            })
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        }.onFailure { fail() }
    }
    DisposableEffect(owner) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { discard(); dismiss() }
        }
        owner?.lifecycle?.addObserver(listener)
        onDispose { owner?.lifecycle?.removeObserver(listener); discard() }
    }
    LaunchedEffect(recognizer, state.held) {
        if (state.busy) {
            delay(if (state.held) 60_000L else 12_000L)
            if (state.busy) fail()
        }
    }
    ChatDialog(
        title = "本机语音输入", dismiss = { discard(); dismiss() },
        body = {
            Text(when {
                state.held -> "正在听 · 松开转写，上滑取消"
                state.busy -> "转写中…"
                else -> "转写结果会填入草稿，不会自动发送。"
            }, style = t.typography.body)
            if (state.preview.isNotBlank()) Text(state.preview, style = t.typography.body)
            Box(
                Modifier.fillMaxWidth().heightIn(min = t.metrics.touchTargetMin * 2)
                    .background(if (state.held) t.colors.accent else t.colors.surfaceElevated, RoundedCornerShape(t.radii.lg))
                    .semantics {
                        role = Role.Button
                        onClick(if (state.held) "结束录音" else "开始录音") {
                            if (state.held) release() else begin()
                            true
                        }
                    }
                    .pointerInput(state) {
                        val threshold = t.metrics.touchTargetMin.toPx()
                        awaitEachGesture {
                            val start = awaitFirstDown()
                            if (state.busy) return@awaitEachGesture
                            start.consume()
                            begin()
                            var commit = false
                            try {
                                while (true) {
                                    val pointer = awaitPointerEvent().changes.firstOrNull { it.id == start.id } ?: break
                                    if (pointer.isConsumed || start.position.y - pointer.position.y > threshold) break
                                    pointer.consume()
                                    if (!pointer.pressed) { commit = true; break }
                                }
                            } finally {
                                if (commit) release() else discard()
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Text(if (state.held) "松开结束" else "按住说话", color = if (state.held) t.colors.onAccent else t.colors.textPrimary) }
        },
        actions = { ChatButton("取消") { discard(); dismiss() } },
    )
}
