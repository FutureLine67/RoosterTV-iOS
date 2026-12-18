package com.nuvio.app.features.servers

import androidx.compose.runtime.Composable

internal actual fun importedFiles(folder: String): List<ImportedFile> = emptyList()
@Composable
internal actual fun rememberMediaImport(onResult: (Result<String>) -> Unit): () -> Unit = {}
