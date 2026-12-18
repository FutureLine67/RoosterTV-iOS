package com.nuvio.app.features.servers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.UUID

private fun importFolder(id: String): File {
    require(UUID.fromString(id).toString() == id)
    return File(System.getProperty("user.home"),"Library/Application Support/RoosterTV/Imported Media/$id")
}

internal actual fun importedFiles(folder: String): List<ImportedFile> = importFolder(folder).listFiles().orEmpty()
    .filter { it.isFile }.map { ImportedFile(it.name,it.toURI().toASCIIString(),it.length()) }

@Composable
internal actual fun rememberMediaImport(onResult: (Result<String>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val result = rememberUpdatedState(onResult)
    return {
        EventQueue.invokeLater {
            val picker = FileDialog(null as Frame?, "Import movies and episodes", FileDialog.LOAD)
            val files = try {
                picker.isMultipleMode = true
                picker.isVisible = true
                picker.files
            } finally { picker.dispose() }
            if (files.isNotEmpty()) scope.launch {
                result.value(withContext(Dispatchers.IO) {
                    runCatching {
                        val id = UUID.randomUUID().toString()
                        val folder = importFolder(id)
                        require(files.all { it.isFile && it.length() > 0 && supportedMediaName(it.name) }) { "Choose video files." }
                        check(folder.mkdirs())
                        try {
                            files.forEach { it.copyTo(File(folder,it.name)) }
                        } catch (failure: Exception) {
                            folder.listFiles().orEmpty().forEach { it.delete() }
                            folder.delete()
                            throw failure
                        }
                        id
                    }
                })
            }
        }
    }
}
