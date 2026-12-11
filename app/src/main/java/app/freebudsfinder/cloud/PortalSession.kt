package app.freebudsfinder.cloud

import java.util.Locale

internal const val HUAWEI_ORIGIN = "https://cloud.huawei.com"
internal const val HUAWEI_FIND_PAGE = "$HUAWEI_ORIGIN/webFindPhone.html"

internal class PortalSession private constructor(private val cookies: MutableMap<String, Cookie>) {
    private class Cookie(val name: String, val value: String)

    val csrf: String? get() = value("csrftoken", "hicloud_csrf", "csrf_token", "xsrf-token", "_csrf")
    val account: String? get() = value("user_id", "userid", "uid")
    val isUsable: Boolean get() = csrf != null && account != null && value("jsessionid", "hwwafsesid") != null

    fun header(): String = cookies.values.joinToString("; ") { "${it.name}=${it.value}" }

    fun absorb(headers: List<String>) {
        for (header in headers) {
            val field = header.substringBefore(';')
            val attributes = header.substringAfter(';', "").lowercase(Locale.ROOT)
            val domain = attributes.split(';').map { it.trim() }.firstOrNull { it.startsWith("domain=") }
                ?.substringAfter('=')?.removePrefix(".")
            if (domain != null && domain !in setOf("cloud.huawei.com", "huawei.com")) continue
            val expires = attributes.split(';').any { it.trim() == "max-age=0" || (it.trim().startsWith("expires=") && "1970" in it) }
            val cookie = parseField(field) ?: continue
            val key = cookie.name.lowercase(Locale.ROOT)
            if (expires || (cookie.value.isEmpty() && key in cookies)) cookies.remove(key)
            else if (cookie.value.isNotEmpty()) cookies[key] = cookie
        }
    }

    private fun value(vararg aliases: String): String? = aliases.firstNotNullOfOrNull { cookies[it]?.value }

    companion object {
        fun fromHeader(raw: String?): PortalSession? {
            if (raw.isNullOrBlank() || raw.length > 32768 || raw.any { it.code < 32 || it.code > 126 }) return null
            val input = raw.trim().let { if (it.startsWith("Cookie:", ignoreCase = true)) it.substring(7).trim() else it }
            val cookies = linkedMapOf<String, Cookie>()
            for (field in input.split(';')) {
                val cookie = parseField(field) ?: continue
                if (cookie.value.isNotEmpty()) cookies[cookie.name.lowercase(Locale.ROOT)] = cookie
            }
            return PortalSession(cookies).takeIf { it.isUsable }
        }

        private val cookieName = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")

        private fun parseField(field: String): Cookie? {
            if ('=' !in field) return null
            val name = field.substringBefore('=').trim()
            val value = field.substringAfter('=').trim()
            if (!cookieName.matches(name) || value.any { it.code < 33 || it.code > 126 || it == ';' }) return null
            return Cookie(name, value)
        }
    }
}
