@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.nuvio.app.features.servers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject

private fun importFolder(id: String): String {
    require(Regex("[0-9a-fA-F-]{36}").matches(id))
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    return "$support/RoosterTV/Imported Media/$id"
}

internal actual fun importedFiles(folder: String): List<ImportedFile> {
    val base = importFolder(folder)
    val fs = NSFileManager.defaultManager
    return fs.contentsOfDirectoryAtPath(base,null).orEmpty().filterIsInstance<String>().mapNotNull { name ->
        val path = "$base/$name"
        val size = (fs.attributesOfItemAtPath(path,null)?.get(NSFileSize) as? NSNumber)?.longLongValue ?: return@mapNotNull null
        ImportedFile(name,NSURL.fileURLWithPath(path).absoluteString ?: return@mapNotNull null,size)
    }
}

@Composable
internal actual fun rememberMediaImport(onResult: (Result<String>) -> Unit): () -> Unit {
    val presenter = LocalUIViewController.current
    val scope = rememberCoroutineScope()
    val result = rememberUpdatedState(onResult)
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                val urls = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
                if (urls.isEmpty()) return
                scope.launch {
                    result.value(withContext(Dispatchers.Default) {
                        runCatching {
                            val id = NSUUID().UUIDString
                            val base = importFolder(id)
                            val fs = NSFileManager.defaultManager
                            check(fs.createDirectoryAtPath(base,true,null,null))
                            try {
                                urls.forEach { url ->
                                    val name = requireNotNull(url.lastPathComponent)
                                    require(supportedMediaName(name)) { "Choose video files." }
                                    val access = url.startAccessingSecurityScopedResource()
                                    try {
                                        check(fs.copyItemAtPath(requireNotNull(url.path),"$base/$name",null)) { "Could not import $name." }
                                    } finally { if (access) url.stopAccessingSecurityScopedResource() }
                                }
                                check(importedFiles(id).all { it.bytes > 0 })
                                NSURL.fileURLWithPath(base).setResourceValue(true,forKey=NSURLIsExcludedFromBackupKey,error=null)
                            } catch (failure: Exception) {
                                fs.removeItemAtPath(base,null)
                                throw failure
                            }
                            id
                        }
                    })
                }
            }
        }
    }
    return {
        val picker = UIDocumentPickerViewController(documentTypes=listOf("public.movie","public.video","public.audiovisual-content"),inMode=UIDocumentPickerMode.UIDocumentPickerModeImport)
        picker.allowsMultipleSelection = true
        picker.delegate = delegate
        presenter.presentViewController(picker,true,null)
    }
}
