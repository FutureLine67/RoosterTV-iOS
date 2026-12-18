package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.ios_availability_audio_delay_body
import nuvio.composeapp.generated.resources.ios_availability_audio_delay_title
import nuvio.composeapp.generated.resources.ios_availability_background_section
import nuvio.composeapp.generated.resources.ios_availability_downloads_body
import nuvio.composeapp.generated.resources.ios_availability_downloads_title
import nuvio.composeapp.generated.resources.ios_availability_intro
import nuvio.composeapp.generated.resources.ios_availability_network_recovery_body
import nuvio.composeapp.generated.resources.ios_availability_network_recovery_title
import nuvio.composeapp.generated.resources.ios_availability_recording_section
import nuvio.composeapp.generated.resources.ios_availability_recording_storage_body
import nuvio.composeapp.generated.resources.ios_availability_recording_storage_title
import nuvio.composeapp.generated.resources.ios_availability_recording_tools_body
import nuvio.composeapp.generated.resources.ios_availability_recording_tools_title
import nuvio.composeapp.generated.resources.ios_availability_scheduled_recordings_body
import nuvio.composeapp.generated.resources.ios_availability_scheduled_recordings_title
import nuvio.composeapp.generated.resources.ios_availability_sports_checks_body
import nuvio.composeapp.generated.resources.ios_availability_sports_checks_title
import nuvio.composeapp.generated.resources.ios_availability_sports_updates_body
import nuvio.composeapp.generated.resources.ios_availability_sports_updates_title
import nuvio.composeapp.generated.resources.ios_availability_unavailable_section
import nuvio.composeapp.generated.resources.ios_availability_vpn_body
import nuvio.composeapp.generated.resources.ios_availability_vpn_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal data class IosAvailabilityTopic(
    val title: StringResource,
    val description: StringResource,
)

internal object IosAvailabilityCopy {
    val sportsUpdates = IosAvailabilityTopic(
        Res.string.ios_availability_sports_updates_title,
        Res.string.ios_availability_sports_updates_body,
    )
    val downloads = IosAvailabilityTopic(
        Res.string.ios_availability_downloads_title,
        Res.string.ios_availability_downloads_body,
    )
    val scheduledRecordings = IosAvailabilityTopic(
        Res.string.ios_availability_scheduled_recordings_title,
        Res.string.ios_availability_scheduled_recordings_body,
    )
    val recordingStorage = IosAvailabilityTopic(
        Res.string.ios_availability_recording_storage_title,
        Res.string.ios_availability_recording_storage_body,
    )
    val vpn = IosAvailabilityTopic(
        Res.string.ios_availability_vpn_title,
        Res.string.ios_availability_vpn_body,
    )
    val audioDelay = IosAvailabilityTopic(
        Res.string.ios_availability_audio_delay_title,
        Res.string.ios_availability_audio_delay_body,
    )
    val sportsChecks = IosAvailabilityTopic(
        Res.string.ios_availability_sports_checks_title,
        Res.string.ios_availability_sports_checks_body,
    )
    val recordingTools = IosAvailabilityTopic(
        Res.string.ios_availability_recording_tools_title,
        Res.string.ios_availability_recording_tools_body,
    )
    val networkRecovery = IosAvailabilityTopic(
        Res.string.ios_availability_network_recovery_title,
        Res.string.ios_availability_network_recovery_body,
    )

    val backgroundLimited = listOf(sportsUpdates, downloads, scheduledRecordings)
    val recordingDifferences = listOf(recordingStorage)
    val unavailable = listOf(vpn, audioDelay, sportsChecks, recordingTools, networkRecovery)
}

internal fun LazyListScope.iosAvailabilityContent(isTablet: Boolean) {
    item {
        Text(
            text = stringResource(Res.string.ios_availability_intro),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
        )
    }
    availabilitySection(
        title = Res.string.ios_availability_background_section,
        topics = IosAvailabilityCopy.backgroundLimited,
        isTablet = isTablet,
    )
    availabilitySection(
        title = Res.string.ios_availability_recording_section,
        topics = IosAvailabilityCopy.recordingDifferences,
        isTablet = isTablet,
    )
    availabilitySection(
        title = Res.string.ios_availability_unavailable_section,
        topics = IosAvailabilityCopy.unavailable,
        isTablet = isTablet,
    )
}

@Composable
internal fun IosAvailabilityNoticeRow(
    topic: IosAvailabilityTopic,
    isTablet: Boolean,
    onClick: () -> Unit,
) {
    SettingsNavigationRow(
        title = stringResource(topic.title),
        description = stringResource(topic.description),
        icon = SettingsPage.IosAvailability.icon,
        isTablet = isTablet,
        onClick = onClick,
    )
}

private fun LazyListScope.availabilitySection(
    title: StringResource,
    topics: List<IosAvailabilityTopic>,
    isTablet: Boolean,
) {
    item {
        SettingsSection(title = stringResource(title), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                topics.forEachIndexed { index, topic ->
                    if (index > 0) SettingsGroupDivider(isTablet = isTablet)
                    AvailabilityTopicRow(topic)
                }
            }
        }
    }
}

@Composable
private fun AvailabilityTopicRow(topic: IosAvailabilityTopic) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(topic.title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.nuvio.colors.textPrimary,
        )
        Text(
            text = stringResource(topic.description),
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
        )
    }
}
