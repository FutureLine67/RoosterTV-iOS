package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberSideloadUpdateAction(autoCheck: Boolean): (() -> Unit)? = null
