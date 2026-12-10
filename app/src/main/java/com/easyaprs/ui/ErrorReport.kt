package com.easyaprs.ui

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easyaprs.CrashReporter

/** Shows the saved crash/error report with Share and Copy, so it can be sent to the developer. */
@Composable
fun ErrorReportDialog(report: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (report.startsWith("Crash")) "EasyAPRS crashed" else "EasyAPRS hit an error") },
        text = {
            Column {
                Text(
                    "Please share this report so the problem can be fixed. It contains no personal data " +
                        "other than your phone model and Android version.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    report,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "EasyAPRS error report")
                        .putExtra(Intent.EXTRA_TEXT, report)
                    context.startActivity(Intent.createChooser(send, "Share error report"))
                }) { Text("Share") }
                TextButton(onClick = { clipboard.setText(AnnotatedString(report)) }) { Text("Copy") }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                CrashReporter.clear()
                onDismiss()
            }) { Text("Delete") }
        },
    )
}
