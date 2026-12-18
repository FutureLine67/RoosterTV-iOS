package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable

@Composable
internal expect fun rememberSideloadUpdateAction(): (() -> Unit)?

@Composable
internal expect fun SideloadUpdateBannerHost(
    onUpdateClick: () -> Unit,
    onVisibilityChanged: (Boolean) -> Unit,
)
