package com.nuvio.app.connect

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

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
    TextButton(onClick = { ConnectLanPreviewPlatform.show() }) { Text(if (ConnectConfig.LAN_ONLY) "Local TV pairing" else "Local pairing preview") }
}
