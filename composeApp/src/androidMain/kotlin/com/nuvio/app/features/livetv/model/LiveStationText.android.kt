package com.nuvio.app.features.livetv.model

import java.text.Normalizer

internal actual fun stationCompatibilityText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC)
