package app.tv.repository

import app.tv.model.Channel
import java.util.concurrent.ConcurrentHashMap

/**
 * Groups sports channels by league from their names, across every provider category.
 *
 * Provider sports categories are mostly event *slots* ("NFL 04: ...", "US (ESPN+ 028) | ...")
 * whose names change daily with the event on them, so this runs on every load rather than
 * being stored. Rules come from Eaglecast's naming as of Sep 2026 (see the unit tests);
 * when the provider changes its naming, the tests are where to start.
 *
 * Replays never mix with live channels: they get their own "<League> Replays" groups.
 */
object SportsGrouping {

    /** Display order on the Categories screen. */
    val LEAGUES = listOf(
        "NFL", "College Football", "NBA", "WNBA", "MLB", "NHL", "Soccer",
        "Fighting (UFC, Boxing, PPV)", "Motorsports", "Tennis", "Golf",
        FLO, "Other sports events", "Unscheduled event slots",
        "NFL Replays", "NBA Replays", "NHL Replays", "Soccer Replays", "Other Replays",
    )

    private const val OTHER = "Other sports events"

    /**
     * FloSports feeds (Canadian junior hockey, small-college sports, wrestling, pro rugby) stay
     * together in one group rather than spreading into the leagues.
     */
    private const val FLO = "Flo Sports"
    private val floFeed = rx("""^\s*\(FLSP \d+\)""")
    private const val UNSCHEDULED = "Unscheduled event slots"

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /**
     * A league rule: [pattern] decides, but only runs when the lowercased name contains one of
     * [hints] — words the pattern can't match without. Running a dozen case-insensitive patterns
     * over every channel was most of the time this took (Sep 28: 58 ms a pass on a PC, several
     * times that on the box, at every start-up).
     */
    private class Rule(val league: String, val pattern: Regex, vararg val hints: String) {
        fun matches(name: String, lower: String) = hints.any { lower.contains(it) } && pattern.containsMatchIn(name)
    }

    /** Checked in order; first match wins. */
    private val keywordRules: List<Rule> = listOf(
        Rule("NFL", rx("""\bNFL\b|Super Bowl|RedZone"""), "nfl", "super bowl", "redzone"),
        Rule(
            "College Football",
            rx("""\bNCAAF\b|College Football|\bB1G Saturday\b"""),
            "ncaaf",
            "college football",
            "b1g saturday",
        ),
        Rule("WNBA", rx("""\bWNBA\b"""), "wnba"),
        Rule("NBA", rx("""\bNBA\b"""), "nba"),
        Rule("MLB", rx("""\bMLB\b|\bMiLB\b|^.*\|\s*Baseball:"""), "mlb", "milb", "baseball:"),
        Rule("NHL", rx("""\bNHL\b"""), "nhl"),
        Rule(
            "Soccer",
            rx(
                """\bSoccer\b|\bfc:|\bUEFA\b|Premier League|\bLaLiga\b|Serie A|Bundesliga|\bMLS\b|Champions League|\bUSL\b|\bNSL\b|\bLiga\b""",
            ),
            "soccer", "fc:", "uefa", "premier league", "laliga", "serie a", "bundesliga", "mls", "champions league", "usl", "nsl", "liga",
        ),
        Rule(
            "Fighting (UFC, Boxing, PPV)",
            rx("""\bUFC\b|\bPPV\b|Boxing|Wrestling|\bPFL\b|Dana White|\bMMA\b|Fight"""),
            "ufc", "ppv", "boxing", "wrestling", "pfl", "dana white", "mma", "fight",
        ),
        Rule(
            "Motorsports",
            rx("""\bF1\b|F1TV|Formula 1|MotoGP|NASCAR|IndyCar|\bIMSA\b|Carrera Cup"""),
            "f1", "formula 1", "motogp", "nascar", "indycar", "imsa", "carrera cup",
        ),
        Rule("Tennis", rx("""Tennis|\bTC\+|\bATP\b|\bWTA\b"""), "tennis", "tc+", "atp", "wta"),
        Rule("Golf", rx("""\bGolf\b|\bPGA\b|\bLPGA\b"""), "golf", "pga", "lpga"),
    )

    private val replayRules: List<Pair<String, Regex>> = listOf(
        "NFL Replays" to rx("""\bNFL\b"""),
        "NBA Replays" to rx("""\bNBA\b"""),
        "NHL Replays" to rx("""\bNHL\b"""),
        "Soccer Replays" to rx(
            """Champions ?League|Europa ?League|National-League|LaLiga|EFL|Bundes ?Liga|Serie ?A|Premier ?League|SPFL""",
        ),
    )

    private val replay = Rule("", rx("""\bReplay\b|\bHigh ?Lights\b"""), "replay", "highlight", "high light")

    /** "NFL 04:", "(FLSP 001) |", "US (ESPN+ 028) |", "TC+ 1:", "PPV EVENT 02:" — a numbered slot. */
    private val eventSlot = rx("""^\s*(?:US |CA )?\(?[A-Z][A-Z0-9+ ]*?\s?\d{1,3}\s*\)?\s*[:|]""")

    /** Slot with nothing after the separator, or the provider's far-future placeholder date. */
    private val emptySlot = rx("""^[^:|]*[:|]\s*(?:\(\s*2098-.*)?$""")

    /**
     * Pro team nicknames by league. A name counts as a league game when it mentions two teams
     * whose leagues overlap in exactly one league ("Cardinals vs Brewers" → MLB). One team
     * alone is not enough: college teams share many of these nicknames.
     */
    private val teams: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        fun add(league: String, names: String) = names.split(
            ",",
        ).forEach { getOrPut(it.trim()) { mutableSetOf() } += league }
        add(
            "NFL",
            "Cardinals,Falcons,Ravens,Bills,Panthers,Bears,Bengals,Browns,Cowboys,Broncos,Lions,Packers,Texans,Colts,Jaguars,Chiefs,Raiders,Chargers,Rams,Dolphins,Vikings,Patriots,Saints,Giants,Jets,Eagles,Steelers,49ers,Seahawks,Buccaneers,Titans,Commanders",
        )
        add(
            "NBA",
            "Hawks,Celtics,Nets,Hornets,Bulls,Cavaliers,Mavericks,Nuggets,Pistons,Warriors,Rockets,Pacers,Clippers,Lakers,Grizzlies,Heat,Bucks,Timberwolves,Pelicans,Knicks,Thunder,Magic,76ers,Suns,Trail Blazers,Kings,Spurs,Raptors,Jazz,Wizards",
        )
        add(
            "MLB",
            "Diamondbacks,Braves,Orioles,Red Sox,Cubs,White Sox,Reds,Guardians,Rockies,Tigers,Astros,Royals,Angels,Dodgers,Marlins,Brewers,Twins,Mets,Yankees,Athletics,Phillies,Pirates,Padres,Giants,Mariners,Cardinals,Rays,Rangers,Blue Jays,Nationals",
        )
        add(
            "NHL",
            "Ducks,Mammoth,Bruins,Sabres,Flames,Hurricanes,Blackhawks,Avalanche,Blue Jackets,Stars,Red Wings,Oilers,Panthers,Kings,Wild,Canadiens,Predators,Devils,Islanders,Rangers,Senators,Flyers,Penguins,Sharks,Kraken,Blues,Lightning,Maple Leafs,Canucks,Golden Knights,Capitals,Jets",
        )
    }
    private val teamPattern = rx(
        teams.keys.sortedByDescending { it.length }.joinToString("|", """\b(""", """)\b""") { Regex.escape(it) },
    )
    private val teamKeys = teams.keys.associateBy { it.lowercase() }

    /**
     * The league group for [channel], or null if it isn't a sports channel this recognises.
     * Remembered by name and category: each load asks for every channel more than once, and most
     * names are the same from one load to the next.
     */
    fun classify(channel: Channel): String? {
        val key = channel.name + '\u0000' + channel.group.orEmpty()
        cache[key]?.let { return it.takeUnless { it == NONE } }
        if (cache.size > CACHE_MAX) cache.clear()
        return classifyUncached(channel).also { cache[key] = it ?: NONE }
    }

    private val cache = ConcurrentHashMap<String, String>()
    private const val NONE = "\u0000"
    private const val CACHE_MAX = 30_000

    private fun classifyUncached(channel: Channel): String? {
        val name = channel.name
        val category = channel.group.orEmpty()

        if (floFeed.containsMatchIn(name) || category.contains("Flo Sports", ignoreCase = true)) return FLO
        val lower = name.lowercase()
        if (replay.matches(name, lower) || category.contains("Replay", ignoreCase = true)) {
            return replayRules.firstOrNull { it.second.containsMatchIn(name) }?.first ?: "Other Replays"
        }
        keywordRules.firstOrNull { it.matches(name, lower) }?.let { return it.league }
        teamLeague(name)?.let { return it }
        if (eventSlot.containsMatchIn(name)) return if (emptySlot.matches(name)) UNSCHEDULED else OTHER
        return null
    }

    /**
     * Minor-league and junior games reuse pro nicknames ("Powell River Kings", "Bristol Bears").
     * Flo labels its sport in lowercase ("| hockey:", "| rugby:"), and age groups show as U13/AAA.
     */
    private val notProGame = Regex("""\|\s*[a-z]+:|\bU\d{2}\b|\bAAA\b""")

    private fun teamLeague(name: String): String? {
        // Cheap test first: [matchup] backtracks from every character of a name with no "vs" or "@"
        // in it, and most names have neither (Sep 28: most of a second of each start-up).
        if (!name.contains(" vs", ignoreCase = true) && !name.contains(" @ ")) return null
        if (notProGame.containsMatchIn(name)) return null
        // Only the two sides of "A vs B" count, so "Magic City Jai_Alai: Warriors vs. Renegades" isn't NBA.
        val match = matchup.find(name) ?: return null
        val left = leaguesIn(match.groupValues[1]) ?: return null
        val right = leaguesIn(match.groupValues[2]) ?: return null
        return (left intersect right).singleOrNull()
    }

    /** "<side> vs <side>" or "<side> @ <side>"; a side stops at ':', '|' or '('. */
    private val matchup = rx("""([^:|(]+?)\s+(?:vs\.?|@)\s+([^:|(]+)""")

    /** Leagues of the pro team named in [side], or null if it names none. */
    private fun leaguesIn(side: String): Set<String>? = teamPattern.findAll(side)
        .mapNotNull { teamKeys[it.value.lowercase()] }
        .map { teams.getValue(it) }
        .reduceOrNull { a, b -> a union b }
}
