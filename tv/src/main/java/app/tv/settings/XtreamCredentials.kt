package app.tv.settings

/**
 * One Xtream Codes login, as typed on the TV. Stored on the device only — never in the repo.
 */
data class XtreamCredentials(val serverUrl: String, val username: String, val password: String) {
    companion object {
        /**
         * Normalises what someone typed with a remote: adds http:// when no scheme was given,
         * and strips a trailing slash or a pasted player_api.php / get.php path.
         */
        fun normalizeServerUrl(input: String): String {
            var url = input.trim()
            if (!url.contains("://")) url = "http://$url"
            url = url.substringBefore('?')
            for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php")) {
                if (url.endsWith(suffix, ignoreCase = true)) url = url.dropLast(suffix.length)
            }
            return url.trimEnd('/')
        }
    }
}
