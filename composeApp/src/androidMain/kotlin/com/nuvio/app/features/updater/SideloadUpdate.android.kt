package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberSideloadUpdateAction(): (() -> Unit)? = null

@Composable
internal actual fun SideloadUpdateBannerHost(
    onUpdateClick: () -> Unit,
    onVisibilityChanged: (Boolean) -> Unit,
) = Unit
