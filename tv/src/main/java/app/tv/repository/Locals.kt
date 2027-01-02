package app.tv.repository

import app.tv.model.Channel

/**
 * Finds the provider's local-station categories: broadcast affiliates listed by market with their
 * call sign ("Albany NBC 13 (WNYT)", "Seattle CBS 7 (KIRO)"). A category is local when most of its
 * channels carry a North American call sign, or — for lists that leave call signs out, like
 * "🍁 CA Locals" ("CBC CALGARY") — when the provider names it "Locals".
 */
object Locals {
    /** "(WNYT)", "(KIRO)", "(CFTO)", "(WSB)", "(KXAS-DT)". */
    private val callSign = Regex("""\([CKW][A-Z]{2,3}(?:-[A-Z0-9]+)?\)""")

    fun hasCallSign(name: String) = callSign.containsMatchIn(name)

    fun localCategories(channels: List<Channel>): Set<String> = channels.groupBy { it.group }
        .filter { (group, list) ->
            group != null &&
                (group.contains("Local", ignoreCase = true) || list.count { hasCallSign(it.name) } * 2 > list.size)
        }
        .keys.filterNotNull().toSet()
}
