package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.Composable

/**
 * Lets the user pick a guide file (.xml or .xml.gz); returns a function that opens the picker.
 * [onResult] gets the guide link to save ("upload:<id>"), `null` when they cancelled, or the error
 * (the file isn't a TV guide, or there's no picker on this platform).
 */
@Composable
internal expect fun rememberGuideFilePicker(onResult: (Result<String?>) -> Unit): () -> Unit
