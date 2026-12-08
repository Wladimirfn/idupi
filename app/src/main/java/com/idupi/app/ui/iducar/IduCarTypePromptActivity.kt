package com.idupi.app.ui.iducar

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.idupi.app.ui.theme.IDUPITheme

/**
 * R9c: the car display has no practical keyboard, so the voice dock's keyboard
 * button opens this small input screen on the phone's default display.
 *
 * It is a normal phone Activity (the app has no show-over-lock-screen pattern):
 * a single focused field with the soft keyboard up, a send button and the Send
 * IME action. On submit it hands the trimmed text to [IduCarTypedPromptBus] and
 * finishes; Back and Cancel only close it. Blank input is ignored.
 */
class IduCarTypePromptActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SOFT_INPUT_STATE_ALWAYS_VISIBLE is also declared in the manifest; set
        // it here too so the keyboard comes up even if the manifest is merged
        // differently on an OEM build.
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        Log.i(TAG, IduCarTypedPromptPolicy.OPENED_LOG)
        setContent {
            IDUPITheme {
                IduCarTypePromptScreen(
                    onSubmit = ::submit,
                    onCancel = ::finish,
                )
            }
        }
        // The field requests focus on the first composition; asking the window
        // for the IME as well removes the first-frame dependency on the OEM.
        window.decorView.post {
            WindowCompat.getInsetsController(window, window.decorView)
                .show(WindowInsetsCompat.Type.ime())
        }
    }

    private fun submit(raw: String) {
        val prompt = IduCarTypedPromptPolicy.normalize(raw) ?: return
        if (!IduCarTypedPromptBus.submit(prompt)) return
        Log.i(TAG, IduCarTypedPromptPolicy.submittedLogLine(prompt))
        finish()
    }

    private companion object {
        const val TAG = "IduCarTypePrompt"
    }
}

@Composable
private fun IduCarTypePromptScreen(
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val canSend = IduCarTypedPromptPolicy.normalize(text) != null

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
            ) {
                Text(
                    text = IduCarTypedPromptPolicy.TITLE,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    placeholder = { Text(IduCarTypedPromptPolicy.PLACEHOLDER) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSubmit(text) }),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onCancel) {
                        Text(IduCarTypedPromptPolicy.CANCEL_LABEL)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onSubmit(text) },
                        enabled = canSend,
                    ) {
                        Text(IduCarTypedPromptPolicy.SEND_LABEL)
                    }
                }
            }
        }
    }
}

/**
 * Launches [IduCarTypePromptActivity] on the phone's default display even when
 * the caller runs on the car's virtual display.
 */
internal object IduCarTypedPromptLauncher {

    fun start(context: Context) {
        val intent = Intent(context, IduCarTypePromptActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            .toBundle()
        runCatching { context.startActivity(intent, options) }
    }
}
