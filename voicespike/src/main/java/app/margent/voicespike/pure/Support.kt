package app.margent.voicespike.pure

/** The four language lists of an android.speech.RecognitionSupport, copied out as plain data. */
data class SupportLists(
    val installedOnDevice: List<String>,
    val pendingOnDevice: List<String>,
    val supportedOnDevice: List<String>,
    val online: List<String>,
)

enum class OnDeviceStatus(val label: String) {
    INSTALLED("installed"),
    PENDING("download pending"),
    DOWNLOADABLE("downloadable"),
    NONE("none"),
}

object Support {
    private fun normalise(tag: String) = tag.trim().replace('_', '-').lowercase()

    /**
     * A list entry matches the wanted tag when it is the same tag, or when one of the two is a
     * bare language ("hu") and the other is that language with a region ("hu-HU").
     * "en-GB" does not match "en-US".
     */
    fun matches(entry: String, wanted: String): Boolean {
        val e = normalise(entry)
        val w = normalise(wanted)
        if (e == w) return true
        val eParts = e.split('-')
        val wParts = w.split('-')
        if (eParts[0] != wParts[0]) return false
        return eParts.size == 1 || wParts.size == 1
    }

    private fun List<String>.has(lang: String) = any { matches(it, lang) }

    fun onDevice(lists: SupportLists, lang: String): OnDeviceStatus = when {
        lists.installedOnDevice.has(lang) -> OnDeviceStatus.INSTALLED
        lists.pendingOnDevice.has(lang) -> OnDeviceStatus.PENDING
        lists.supportedOnDevice.has(lang) -> OnDeviceStatus.DOWNLOADABLE
        else -> OnDeviceStatus.NONE
    }

    fun online(lists: SupportLists, lang: String): Boolean = lists.online.has(lang)

    /** Same primary language, different region: worth reporting when the exact tag is missing. */
    fun otherRegions(list: List<String>, lang: String): List<String> {
        val primary = normalise(lang).substringBefore('-')
        return list.filter { normalise(it).substringBefore('-') == primary && !matches(it, lang) }
    }

    fun format(service: String, lang: String, lists: SupportLists): String {
        val onDevice = onDevice(lists, lang)
        val online = online(lists, lang)
        val nearby = (lists.installedOnDevice + lists.pendingOnDevice + lists.supportedOnDevice + lists.online)
            .let { otherRegions(it, lang) }
            .distinct()
        return buildString {
            append("$service · $lang: on-device ${onDevice.label}, online ${if (online) "yes" else "no"}")
            append(" (list sizes: installed ${lists.installedOnDevice.size}, pending ${lists.pendingOnDevice.size},")
            append(" downloadable ${lists.supportedOnDevice.size}, online ${lists.online.size})")
            if (onDevice == OnDeviceStatus.NONE && !online && nearby.isNotEmpty()) {
                append(" · other regions listed: ${nearby.joinToString()}")
            }
        }
    }

    /** The raw lists, so a "none" verdict can be checked by eye. */
    fun formatLists(lists: SupportLists): String = buildString {
        appendLine("    installed: ${lists.installedOnDevice.sorted()}")
        appendLine("    pending: ${lists.pendingOnDevice.sorted()}")
        appendLine("    downloadable: ${lists.supportedOnDevice.sorted()}")
        append("    online: ${lists.online.sorted()}")
    }
}
