package com.nuvio.app.features.home

import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.core.i18n.localizedMediaTypeLabelAsync
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.OPEN_SUBTITLES_MANIFEST_URL
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.search.currentMySourcesCatalogScope
import com.nuvio.app.features.search.discoverCatalogs
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.features.servers.ServerCatalog
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.home_catalog_default_title
import org.jetbrains.compose.resources.getString

data class HomeCatalogDefinition(
    val key: String,
    val defaultTitle: String,
    val catalogName: String,
    val addonName: String,
    val manifestUrl: String,
    val type: String,
    val catalogId: String,
    val supportsPagination: Boolean,
    val descriptorSignature: String,
    val serverConnectionId: String? = null,
    val iptvTarget: CatalogTarget.Iptv? = null,
) {
    val cacheKey: String
        get() = "$key|$descriptorSignature"

    fun titleFor(showCatalogType: Boolean): String =
        if (showCatalogType) defaultTitle else catalogName
}

fun buildAddonCatalogRefreshSignature(addons: List<ManagedAddon>): List<String> =
    addons.enabledAddons().map { addon ->
        val signature = CatalogDescriptorSignature()
        signature.addAddon(addon)
        signature.addAddonRefreshState(addon)
        addon.manifest?.let { manifest ->
            signature.addManifest(manifest)
            manifest.catalogs.forEach(signature::addCatalog)
        }
        signature.value()
    }.sorted()

internal fun ManagedAddon.canSupplyHomeCatalog(): Boolean =
    enabled && manifestUrl != OPEN_SUBTITLES_MANIFEST_URL &&
        (manifest?.catalogs?.any { catalog -> catalog.extra.none { it.isRequired } } ?: true)

suspend fun buildHomeCatalogDefinitions(addons: List<ManagedAddon>): List<HomeCatalogDefinition> {
    val addonDefinitions = addons.enabledAddons().mapNotNull { addon ->
        val manifest = addon.manifest ?: return@mapNotNull null
        addon to manifest
    }.flatMap { (addon, manifest) ->
        manifest.catalogs
            .filter { catalog -> catalog.extra.none { it.isRequired } }
            .map { catalog ->
                HomeCatalogDefinition(
                    key = "${manifest.id}:${catalog.type}:${catalog.id}",
                    defaultTitle = getString(
                        Res.string.home_catalog_default_title,
                        catalog.name,
                        localizedMediaTypeLabelAsync(catalog.type),
                    ),
                    catalogName = catalog.name,
                    addonName = addon.displayTitle,
                    manifestUrl = addon.manifestUrl,
                    type = catalog.type,
                    catalogId = catalog.id,
                    supportsPagination = catalog.supportsPagination(),
                    descriptorSignature = buildHomeCatalogDescriptorSignature(addon, manifest, catalog),
                )
            }
    }.distinctBy(HomeCatalogDefinition::key)
    val serverDefinitions = ServerCatalog.homeDefinitions()
    val vodCatalog = com.nuvio.app.features.livetv.data.LiveTvPreferences.currentSettings().vodCatalog
    if (!AppFeaturePolicy.sourceLibraryOnly && !vodCatalog) {
        return addonDefinitions + serverDefinitions
    }
    val scope = currentMySourcesCatalogScope()
    val iptvDefinitions = scope.discoverCatalogs().mapNotNull { option ->
        val category = option.iptvCategory ?: return@mapNotNull null
        HomeCatalogDefinition(
            key = option.key,
            defaultTitle = getString(Res.string.home_catalog_default_title, option.catalogName,
                localizedMediaTypeLabelAsync(option.type)),
            catalogName = option.catalogName,
            addonName = option.addonName,
            manifestUrl = "",
            type = option.type,
            catalogId = option.catalogId,
            supportsPagination = true,
            descriptorSignature = "${scope.profile}:${scope.version}:${scope.settings.vodMergeDuplicates}:${option.catalogName}",
            iptvTarget = CatalogTarget.Iptv(category, scope.profile),
        )
    }
    return iptvDefinitions + serverDefinitions + (if (vodCatalog) emptyList() else addonDefinitions)
}

private fun buildHomeCatalogDescriptorSignature(
    addon: ManagedAddon,
    manifest: AddonManifest,
    catalog: AddonCatalog,
): String {
    val signature = CatalogDescriptorSignature()
    signature.addAddon(addon)
    signature.addManifest(manifest)
    signature.addCatalog(catalog)
    return signature.value()
}

private class CatalogDescriptorSignature {
    private var hash = -3750763034362895579L

    fun add(value: String?) {
        val text = value.orEmpty()
        mix(text.length)
        text.forEach { character -> mix(character.code) }
    }

    fun add(value: Boolean) {
        mix(if (value) 1 else 0)
    }

    fun add(value: Int?) {
        mix(value ?: Int.MIN_VALUE)
    }

    fun addAddon(addon: ManagedAddon) {
        // Keep cache identity tied to the catalog source, not transient manifest refresh state.
        add(addon.userSetName)
        add(addon.enabled)
        add(addon.manifestUrl)
    }

    fun addAddonRefreshState(addon: ManagedAddon) {
        add(addon.isRefreshing)
        add(addon.errorMessage)
    }

    fun addManifest(manifest: AddonManifest) {
        add(manifest.id)
        add(manifest.name)
        add(manifest.version)
        add(manifest.description)
        add(manifest.logoUrl)
        add(manifest.transportUrl)
        manifest.types.forEach(::add)
        manifest.idPrefixes.forEach(::add)
        manifest.resources.forEach { resource ->
            add(resource.name)
            resource.types.forEach(::add)
            resource.idPrefixes.forEach(::add)
        }
        add(manifest.behaviorHints.configurable)
        add(manifest.behaviorHints.configurationRequired)
        add(manifest.behaviorHints.adult)
        add(manifest.behaviorHints.p2p)
    }

    fun addCatalog(catalog: AddonCatalog) {
        add(catalog.type)
        add(catalog.id)
        add(catalog.name)
        add(catalog.supportsPagination())
        catalog.extra.forEach { extra ->
            add(extra.name)
            add(extra.isRequired)
            extra.options.forEach(::add)
            add(extra.optionsLimit)
        }
    }

    fun value(): String = hash.toULong().toString(16)

    private fun mix(value: Int) {
        hash = (hash xor value.toLong()) * 1099511628211L
    }
}

internal fun String.displayLabel(): String = localizedMediaTypeLabel(this)
