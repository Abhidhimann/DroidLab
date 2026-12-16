package dev.droidlab.app.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.droidlab.app.BuildConfig
import dev.droidlab.app.core.CallLog
import dev.droidlab.app.server.ServerState
import dev.droidlab.app.tunnel.TunnelManager
import dev.droidlab.app.ui.theme.DroidLabTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabScreen(state: LabState, onIntent: (LabIntent) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("DroidLab") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { ServerCard(state, onIntent) }
            item { ConnectCard(state, onIntent) }
            item { SetupCard(state, onIntent) }
            item { FullControlCard(state, onIntent) }
            if (!state.fullControl) item { AllowlistCard(state, onIntent) }
            item { LogHeader(state, onIntent) }
            if (state.rejected.count > 0) {
                item {
                    Text(
                        "${state.rejected.count} call(s) rejected for a missing or wrong token, last at ${timeFormat.format(Date(state.rejected.lastMillis))}",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (state.log.isEmpty()) {
                item { Text("No calls yet.", style = MaterialTheme.typography.bodySmall) }
            }
            items(state.log, key = { "${it.timeMillis}-${it.path}-${it.hashCode()}" }) { LogRow(it) }
            item { AboutRow(onIntent) }
        }
    }
}

@Composable
private fun ServerCard(state: LabState, onIntent: (LabIntent) -> Unit) = Section("Server") {
    val (label, color) = when (val s = state.server) {
        ServerState.Stopped -> "Stopped" to MaterialTheme.colorScheme.onSurfaceVariant
        ServerState.Starting -> "Starting…" to MaterialTheme.colorScheme.onSurfaceVariant
        is ServerState.Running -> "Running on 127.0.0.1:${s.port}" to Ok
        is ServerState.Failed -> "Failed: ${s.message}" to MaterialTheme.colorScheme.error
    }
    Text(label, color = color, style = MaterialTheme.typography.bodyLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = state.portInput,
            onValueChange = { onIntent(LabIntent.PortChanged(it)) },
            label = { Text("Port") },
            enabled = !state.isRunning,
            singleLine = true,
            isError = state.portError != null,
            supportingText = state.portError?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(120.dp),
        )
        if (state.isRunning) {
            OutlinedButton(onClick = { onIntent(LabIntent.StopServer) }) { Text("Stop server") }
        } else {
            Button(onClick = { onIntent(LabIntent.StartServer) }) { Text("Start server") }
        }
    }
    if (!state.accessibilityOn) {
        Text(
            "Accessibility is off: only /, /status and /devices will work.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ConnectCard(state: LabState, onIntent: (LabIntent) -> Unit) = Section("Connect the agent") {
    Text("Bearer token", style = MaterialTheme.typography.labelLarge)
    Text(
        if (state.tokenVisible) state.token else "•".repeat(24),
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onIntent(LabIntent.ToggleTokenVisible) }) { Text(if (state.tokenVisible) "Hide" else "Show") }
        TextButton(onClick = { onIntent(LabIntent.CopyToken) }) { Text("Copy token") }
        TextButton(onClick = { onIntent(LabIntent.RotateToken) }) { Text("Rotate") }
    }
    HorizontalDivider()
    if (state.tunnelAvailable) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Built-in tunnel", style = MaterialTheme.typography.labelLarge)
                Text(
                    state.namedHost?.let { "Named: $it" } ?: "Quick tunnel. The URL changes on every start.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(checked = state.builtInTunnel, onCheckedChange = { onIntent(LabIntent.SetBuiltInTunnel(it)) })
        }
    }
    if (state.tunnelAvailable && state.builtInTunnel) {
        NamedTunnelRow(state, onIntent)
        TunnelStatus(state, onIntent)
    } else {
        Text("Tunnel (run in Termux, then copy the trycloudflare.com URL it prints)", style = MaterialTheme.typography.labelLarge)
        Text(state.tunnelCommand, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onIntent(LabIntent.CopyTunnelCommand) }) { Text("Copy command") }
            TextButton(onClick = { onIntent(LabIntent.CopyViewToken) }) { Text("Copy view token") }
        }
        Text("Live view: open <tunnel URL>/view in a browser and paste the view token.", style = MaterialTheme.typography.bodySmall)
    }
    Text(
        "Give the agent the URL and token through its MCP or environment settings, not chat. " +
            "If the token was pasted in chat, rotate it afterwards.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun NamedTunnelRow(state: LabState, onIntent: (LabIntent) -> Unit) {
    when {
        state.namedHost != null -> TextButton(onClick = { onIntent(LabIntent.RemoveNamedTunnel) }) { Text("Use quick tunnel") }
        !state.editingNamed -> TextButton(onClick = { onIntent(LabIntent.EditNamedTunnel) }) { Text("Use named tunnel") }
        else -> {
            OutlinedTextField(
                value = state.namedHostInput,
                onValueChange = { onIntent(LabIntent.NamedHostChanged(it)) },
                label = { Text("Hostname") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.namedTokenInput,
                onValueChange = { onIntent(LabIntent.NamedTokenChanged(it)) },
                label = { Text("Token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                isError = state.namedError != null,
                supportingText = state.namedError?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onIntent(LabIntent.SaveNamedTunnel) }) { Text("Save") }
                TextButton(onClick = { onIntent(LabIntent.CancelNamedTunnel) }) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun TunnelStatus(state: LabState, onIntent: (LabIntent) -> Unit) {
    when (val tunnel = state.tunnel) {
        TunnelManager.State.Off -> Text(
            if (state.isRunning) "Off" else "Starts with the server.",
            style = MaterialTheme.typography.bodyMedium,
        )
        TunnelManager.State.Starting -> {
            Text("Connecting to Cloudflare…", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onIntent(LabIntent.CopyTunnelLog) }) { Text("Copy tunnel log") }
        }
        is TunnelManager.State.Running -> {
            Text(tunnel.url, fontFamily = FontFamily.Monospace, color = Ok, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onIntent(LabIntent.CopyTunnelUrl) }) { Text("Copy URL") }
                TextButton(onClick = { onIntent(LabIntent.CopyEnv) }) { Text("Copy .env") }
            }
            Text(
                "MCP: register the phone once for all your projects, no skill or script in any repo. " +
                    "The command is for Claude Code; the JSON is the mcpServers entry other clients take.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onIntent(LabIntent.CopyMcpCommand) }) { Text("Copy MCP command") }
                TextButton(onClick = { onIntent(LabIntent.CopyMcpJson) }) { Text("Copy MCP JSON") }
            }
            Text("Live view: the screen in any browser, read-only, with its own token in the link.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onIntent(LabIntent.CopyLiveView) }) { Text("Copy live view") }
                TextButton(onClick = { onIntent(LabIntent.ShareLiveView) }) { Text("Share live view") }
            }
            TextButton(onClick = { onIntent(LabIntent.CopyTunnelLog) }) { Text("Copy tunnel log") }
        }
        is TunnelManager.State.Failed -> {
            Text(tunnel.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            state.tunnelLog.forEach {
                Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
            }
            TextButton(onClick = { onIntent(LabIntent.CopyTunnelLog) }) { Text("Copy tunnel log") }
        }
    }
}

@Composable
private fun SetupCard(state: LabState, onIntent: (LabIntent) -> Unit) = Section("Phone setup") {
    SetupRow(
        done = state.accessibilityOn,
        title = "Accessibility service",
        detail = "Settings → Accessibility → DroidLab → On. On Android 13+ a sideloaded app is blocked until you open " +
            "App info → ⋮ → Allow restricted settings.",
    ) {
        TextButton(onClick = { onIntent(LabIntent.OpenAppInfo) }) { Text("App info") }
        TextButton(onClick = { onIntent(LabIntent.OpenAccessibilitySettings) }) { Text("Accessibility") }
    }
    SetupRow(state.canInstallPackages, "Install unknown apps", "Lets DroidLab install the app under test.") {
        TextButton(onClick = { onIntent(LabIntent.OpenInstallSources) }) { Text("Allow") }
    }
    SetupRow(state.batteryUnrestricted, "Battery unrestricted", "Otherwise the phone may kill the server in the background.") {
        TextButton(onClick = { onIntent(LabIntent.RequestBatteryExemption) }) { Text("Allow") }
    }
    SetupRow(state.notificationsAllowed, "Notifications", "Shows the running server with a Stop button.") {
        TextButton(onClick = { onIntent(LabIntent.RequestNotifications) }) { Text("Allow") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Auto-confirm installs", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Tap Update on Android's installer dialog when an allowlisted app is already installed. A first install always needs your tap.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(checked = state.autoConfirmInstall, onCheckedChange = { onIntent(LabIntent.SetAutoConfirmInstall(it)) })
    }
    Text(
        "Keep the screen on and unlocked while tests run (Developer options → Stay awake).",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SetupRow(done: Boolean, title: String, detail: String, actions: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (done) "✓" else "✗", color = if (done) Ok else MaterialTheme.colorScheme.error, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!done) Row(Modifier.padding(start = 16.dp)) { actions() }
}

@Composable
private fun FullControlCard(state: LabState, onIntent: (LabIntent) -> Unit) = Card(Modifier.fillMaxWidth()) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Full phone control", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(checked = state.fullControl, onCheckedChange = { onIntent(LabIntent.SetFullControl(it)) })
    }
    if (state.confirmFullControl) {
        AlertDialog(
            onDismissRequest = { onIntent(LabIntent.DismissFullControl) },
            title = { Text("Give the agent full control?") },
            confirmButton = {
                TextButton(onClick = { onIntent(LabIntent.ConfirmFullControl) }) {
                    Text("Turn on", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { onIntent(LabIntent.DismissFullControl) }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AllowlistCard(state: LabState, onIntent: (LabIntent) -> Unit) = Section("Allowlisted packages") {
    Text(
        "The agent can only see, control, install and launch these apps. Anything else in the foreground gets 403. " +
            "Grant their runtime permissions by hand: permission dialogs are off limits too.",
        style = MaterialTheme.typography.bodySmall,
    )
    if (state.allowlist.isEmpty()) {
        Text(
            "Nothing allowlisted yet. Add the package name of the app under test (for example com.example.shop); until then the agent can't see or touch anything.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    state.allowlist.forEach { pkg ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(pkg, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { onIntent(LabIntent.RemovePackage(pkg)) }) { Text("Remove") }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = state.newPackage,
            onValueChange = { onIntent(LabIntent.NewPackageChanged(it)) },
            label = { Text("Package name") },
            singleLine = true,
            isError = state.newPackageError != null,
            supportingText = state.newPackageError?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onIntent(LabIntent.AddPackage) }),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Button(onClick = { onIntent(LabIntent.AddPackage) }, enabled = state.newPackage.isNotBlank()) { Text("Add") }
    }
}

@Composable
private fun LogHeader(state: LabState, onIntent: (LabIntent) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Recent API calls", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (state.log.isNotEmpty() || state.rejected.count > 0) TextButton(onClick = { onIntent(LabIntent.ClearLog) }) { Text("Clear") }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

@Composable
private fun LogRow(entry: CallLog.Entry) {
    val color = when {
        entry.status in 200..299 -> Ok
        entry.status == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.error
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(timeFormat.format(Date(entry.timeMillis)), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        Text(entry.status.toString(), color = color, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        Text(
            "${entry.method} ${entry.path} · ${entry.durationMs} ms",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
    }
}

/** AGPL-3.0: the app says what it is licensed under and where its source is. */
@Composable
private fun AboutRow(onIntent: (LabIntent) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "DroidLab ${BuildConfig.VERSION_NAME} · free software under ${BuildConfig.LICENSE}, with no warranty",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onIntent(LabIntent.OpenSource) }) { Text("Source") }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

private val Ok = Color(0xFF2E7D32)

@Preview(showBackground = true)
@Composable
private fun LabScreenPreview() {
    DroidLabTheme {
        LabScreen(
            LabState(
                server = ServerState.Running(8000),
                portInput = "8000",
                token = "abc",
                accessibilityOn = true,
                allowlist = listOf("com.example.shop"),
                log = listOf(CallLog.Entry(0, "GET", "/status", 200, 4), CallLog.Entry(0, "POST", "/tap", 403, 12)),
            ),
            onIntent = {},
        )
    }
}
