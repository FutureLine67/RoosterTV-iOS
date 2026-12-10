package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.Composable

/**
 * Opens the phone's share sheet with the full report as a text attachment.
 * Null on platforms that only offer clipboard actions.
 */
@Composable
internal expect fun rememberReportSharer(): ((title: String, text: String) -> Unit)?
