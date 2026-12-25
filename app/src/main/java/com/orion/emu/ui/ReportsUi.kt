package com.orion.emu.ui

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.orion.emu.core.StringUtils
import com.orion.emu.library.Reports
import java.text.DateFormat
import java.util.Date

/** What a report holds and what it never does; one text for the question and for the page, and true to what [Reports] does. */
private const val SENDS = "A report holds: what went wrong (an error's trace, or how a game's program ended), the last lines the " +
    "game and Orion printed, the Orion version, the phone's make, model, chip and Android version, and the names of the " +
    "Wine, driver, wrapper and translator versions in use and which log options were on. Where you turned on log files " +
    "for a game, the end of the files DXVK, VKD3D-Proton, DXML and the wrapper wrote are in it too."
private const val NEVER = "It never holds: sign-ins or accounts, names, addresses, your files or saves, or your library. Where " +
    "something like that stood in a log line, it is cut out before the report is made. Nothing identifies you or your phone."

/**
 * The question, asked once, the first time something went wrong. The answer is kept: yes sends this and later reports,
 * no deletes what waits and keeps nothing more. Settings changes it at any time.
 */
@Composable
fun ReportAskDialog(answer: (Boolean) -> Unit) {
    val context = LocalContext.current
    val seen = remember { Reports.waiting(context).lastOrNull() }
    GlassDialog("Help fix crashes?", { answer(false) }, actions = {
        ButtonRow {
            GlassButton("No, thanks") { answer(false) }
            AccentButton("Send reports") { answer(true) }
        }
    }) {
        Text("Orion or a game just stopped unexpectedly. May Orion send a small crash report to its developers, now and when this happens again?", Modifier.padding(horizontal = 6.dp), color = Ink)
        Text(SENDS, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium)
        Text(NEVER, Modifier.padding(horizontal = 6.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium)
        Text("You can change this in Settings under Privacy and security, and read the report there before it goes.", Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = InkFaint, style = MaterialTheme.typography.bodySmall)
        if (seen != null) Preview(seen)
    }
}

/** The page behind Settings' "Crash reports" line: the two switches, what waits, and a way to read it and send or delete it. */
@Composable
fun ReportsDialog(close: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    val consent = remember(revision) { Reports.consent(context) }
    val logs = remember(revision) { Reports.includeLogs(context) }
    val waiting = remember(revision) { Reports.waiting(context) }
    GlassDialog("Crash reports", close, actions = { ButtonRow { GlassButton("Close", onClick = close) } }) {
        SettingRow("Send crash reports", detail = "Only after something stops unexpectedly", trailing = {
            Toggle(consent == Reports.Consent.YES) {
                Reports.setConsent(context, if (it) Reports.Consent.YES else Reports.Consent.NO)
                revision++
            }
        }, focusToggleAtTrailing = true)
        SettingRow("Include the logs of that run", detail = "The last lines a game and Orion printed. Without them the report has the trace and the versions only", trailing = {
            Toggle(logs && consent == Reports.Consent.YES) {
                Reports.setIncludeLogs(context, it)
                revision++
            }
        }, focusToggleAtTrailing = true)
        Text(SENDS, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = InkSoft, style = MaterialTheme.typography.bodySmall)
        Text(NEVER, Modifier.padding(horizontal = 6.dp), color = InkSoft, style = MaterialTheme.typography.bodySmall)
        val last = Reports.lastSent(context)
        Text(
            when {
                waiting.isNotEmpty() -> if (consent == Reports.Consent.YES) "${waiting.size} waiting to be sent" else "${waiting.size} waiting for your answer"
                last > 0 -> "Last report sent ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last))}"
                else -> "Nothing has been sent"
            },
            Modifier.padding(horizontal = 6.dp, vertical = 10.dp), color = Ink,
        )
        waiting.lastOrNull()?.let { Preview(it) }
        if (waiting.isNotEmpty()) ButtonRow {
            GlassButton("Delete waiting", tint = Danger) {
                Reports.discard(context)
                revision++
            }
            if (consent == Reports.Consent.YES) GlassButton("Send now") {
                Thread { Reports.sendWaiting(context) }.start()
                revision++
            }
        }
    }
}

@Composable
private fun Preview(file: java.io.File) {
    val entries = remember(file) { Reports.preview(file) }
    val summary = remember(file) { Reports.summary(file) }
    Text("The next report", Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = Ink, style = MaterialTheme.typography.titleSmall)
    Text(
        entries.joinToString("\n") { (name, size) -> "$name  ${StringUtils.formatBytes(size)}" },
        Modifier.padding(horizontal = 6.dp), color = InkSoft, style = MaterialTheme.typography.bodySmall,
    )
    if (summary.isNotBlank()) Text(
        summary, Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = InkFaint,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp)),
    )
}
