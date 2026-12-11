package app.freebudsfinder.screen

import app.freebudsfinder.cloud.CloudDevice
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.CloudReport
import app.freebudsfinder.cloud.PART_CASE
import app.freebudsfinder.cloud.PART_LEFT
import app.freebudsfinder.cloud.PART_MAIN
import app.freebudsfinder.cloud.PART_RIGHT
import app.freebudsfinder.local.TrackedBuds

internal enum class LocationSource { CLOUD, PHONE }

internal data class FinderDevice(val local: TrackedBuds?, val cloud: CloudDevice?) {
    val key: String get() = local?.let { "local:${it.address}" } ?: "cloud:${requireNotNull(cloud).id}"
    val name: String get() = local?.name ?: requireNotNull(cloud).name
}

internal fun finderDevices(local: List<TrackedBuds>, cloud: List<CloudDevice>): List<FinderDevice> {
    val linked = local.mapNotNull { it.cloudId }.toSet()
    return local.map { item -> FinderDevice(item, cloud.firstOrNull { it.id == item.cloudId }) } +
        cloud.filterNot { it.id in linked }.map { FinderDevice(null, it) }
}

internal class LocationFocus(device: FinderDevice, report: CloudReport?, requestedSource: LocationSource?, requestedPart: String?) {
    val source: LocationSource = when {
        device.cloud == null -> LocationSource.PHONE
        device.local == null -> LocationSource.CLOUD
        requestedSource != null -> requestedSource
        report?.hasFix == true -> LocationSource.CLOUD
        device.local.lastSeen != null -> LocationSource.PHONE
        else -> LocationSource.CLOUD
    }
    val parts: List<String> = ((if (device.cloud?.isPro4 == true) listOf(PART_CASE, PART_LEFT, PART_RIGHT) else emptyList()) +
        report?.parts?.keys.orEmpty()).distinct().ifEmpty { listOf(PART_MAIN) }
    val part: String = requestedPart?.takeIf { it in parts }
        ?: parts.firstOrNull { report?.parts?.get(it)?.fix != null } ?: parts.first()
    val fix: CloudFix? = if (source == LocationSource.PHONE) device.local?.lastSeen else report?.parts?.get(part)?.fix
}
