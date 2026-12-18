package com.nuvio.app.features.livetv.player

import kotlin.test.Test
import kotlin.test.assertEquals

class BackupChannelNameTest {
    @Test
    fun channelNamesMatchRegardlessOfSpaces() {
        assertEquals(LiveTvPlayback.backupName("itv1"), LiveTvPlayback.backupName("itv 1"))
    }
}
