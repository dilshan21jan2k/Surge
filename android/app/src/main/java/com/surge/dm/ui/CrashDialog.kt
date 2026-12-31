package com.surge.dm.ui

import com.surge.dm.util.Reports
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.util.CrashLog
import java.text.DateFormat
import java.util.Date

/** Tells the user, once, that Surge closed unexpectedly last time, and lets them report it. */
@Composable
fun CrashDialog(report: CrashLog.Report, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.BugReport, null) },
        title = { Text("Surge closed unexpectedly") },
        text = { CrashDialogContent(report) },
        confirmButton = { TextButton(onClick = { openForm(ctx, Reports.crash(ctx, report)); onDismiss() }) { Text("Report") } },
        dismissButton = {
            Row {
                TextButton(onClick = { copyText(ctx, "Surge crash report", report.text) }) { Text("Copy") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
internal fun CrashDialogContent(report: CrashLog.Report) {
    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(report.time))
    Column {
        Text(
            "${report.title} on $time. Downloads that were running are paused: continue them when you're ready. " +
                "\"Report\" opens a form on Surge's page, with what is below filled in. Nothing is sent before you send it there."
        )
        Spacer(Modifier.height(14.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                report.text.take(20_000),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            )
        }
    }
}
