package com.nuvio.app.connect

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

interface ConnectLanPreviewPresenter {
    fun show()
}

object ConnectLanPreviewPlatform {
    private var presenter: ConnectLanPreviewPresenter? = null

    fun install(presenter: ConnectLanPreviewPresenter) {
        this.presenter = presenter
    }

    internal fun show() = presenter?.show()
}

@Composable
internal actual fun ConnectLanPreviewButton() {
    LaunchedEffect(Unit) {
        if (ConnectConfig.LAN_ONLY) ConnectLanPreviewPlatform.show()
    }
    TextButton(onClick = { ConnectLanPreviewPlatform.show() }) { Text(if (ConnectConfig.LAN_ONLY) "Find nearby TVs" else "Local pairing preview") }
}
