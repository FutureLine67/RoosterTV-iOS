package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable

@Composable
internal expect fun rememberSideloadUpdateAction(autoCheck: Boolean): (() -> Unit)?
