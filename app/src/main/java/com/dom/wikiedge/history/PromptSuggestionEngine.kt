package com.dom.wikiedge.history

import java.util.Locale
import kotlin.random.Random

/**
 * Pure-JVM suggestion engine providing a curated bank of 98 offline curiosity & survival
 * questions (randomly sampled for the empty-chat starter cards) plus history/ZIM helpers.
 */
object PromptSuggestionEngine {

    /**
     * 98 curated offline questions across Medicine & Survival, Science & Nature, History & Rabbit
     * Holes, and Off-Grid Tech, Cooking Chemistry & Psychology.
     */
    val CURATED_EXPLORE_QUESTIONS: List<String> = listOf(
        // Medicine, Human Body & Field Survival
        "What's the actual physiological difference between heat exhaustion and heat stroke?",
        "Why does drinking seawater make you dehydrate faster instead of quenching your thirst?",
        "Why can rewarming a severely hypothermic person's arms and legs too fast trigger cardiac arrest?",
        "How does the mammalian diving reflex instantly slow your heart rate in cold water?",
        "What red-flag symptoms mean a concussion is turning into a dangerous brain bleed hours later?",
        "How do you make an oral rehydration solution with water, salt, and sugar, and why does the ratio matter?",
        "Why can a heart attack cause pain in your left jaw or shoulder when the problem is in your chest?",
        "What should you actually do in the first ten minutes after a venomous pit viper snakebite?",
        "Why does water boil at a lower temperature in the mountains, and does it still kill Giardia at 10,000 feet?",
        "What actually happens inside your lungs and brain during high-altitude edema above 3,000 meters?",
        "How do ibuprofen, acetaminophen, and aspirin work differently, and when is each a bad choice?",
        "Why is it safer to leave a frostbitten foot frozen while hiking out than to thaw and refreeze it?",
        "How does an epinephrine auto-injector reverse anaphylaxis, and why can a biphasic reaction hit later?",
        "What makes rabies almost 100% fatal once symptoms start, and how does it evade the immune system?",
        "When is a tourniquet the right call for severe bleeding, and how long can one safely stay on?",
        "Why does sleeping directly on cold ground sap your body heat so much faster than cold air?",
        "How does the blood-brain barrier decide what enters your brain, and why can't most antibiotics cross it?",
        "What are the telltale differences between poison hemlock and wild carrot when foraging?",
        "Why does a fever make you shiver and feel freezing even when your core temperature is already high?",
        "How can you estimate remaining daylight or find true north without a compass using the sun or stars?",
        "What's the real difference between chlorine dioxide, iodine tablets, and UV light for purifying stream water?",
        "Why do some people go into shock from a deep laceration before losing a fatal amount of blood?",
        "How does your body adapt to thin mountain air over a few weeks by making extra red blood cells?",
        "Why is carbon monoxide so dangerous inside a snow cave or tent, and how does it block oxygen?",
        "Should you close a deep, dirty trail wound in the wilderness or leave it open after irrigating it?",

        // Science, Space, Physics, Nature & Deep Earth
        "Why does the Sun's outer corona burn at over a million kelvin while its surface is only 5,500 kelvin?",
        "How can a millisecond pulsar spin hundreds of times per second without tearing itself apart?",
        "What happens inside a Type Ia supernova that makes its brightness consistent across the universe?",
        "Why do Lagrange points L4 and L5 trap asteroids stably without fuel while L1, L2, and L3 are unstable?",
        "How does Hawking radiation shrink black holes, and why do smaller ones evaporate much faster?",
        "How does the Monty Hall problem double your odds when you switch, and how does it scale to 100 doors?",
        "Why does a spinning bicycle wheel resist tipping, and is gyroscopic precession why bikes stay upright?",
        "How does a cesium-133 atomic clock define a second so precisely it barely drifts in millions of years?",
        "Why does the Banach–Tarski paradox mathematically turn one sphere into two, yet fail on a real orange?",
        "What causes the Mpemba effect where hot water sometimes freezes faster than cold water?",
        "Why can a Prince Rupert's drop survive a hammer blow to its bulb yet shatter if you nick its tail?",
        "How does the Belousov–Zhabotinsky chemical reaction keep oscillating between colors?",
        "Why is mercury liquid at room temperature when its neighbors gold and thallium are solid metals?",
        "How can silica aerogel be over 99% air yet support thousands of times its weight and block a blowtorch?",
        "Why does the Haber–Bosch process need extreme heat and pressure to make ammonia from air?",
        "How does a pistol shrimp snap its claw to create a cavitation bubble nearly as hot as the Sun's surface?",
        "How do tardigrades survive space vacuum, radiation, and extreme cold in a cryptobiotic tun state?",
        "How do mantis shrimp eyes use up to 16 photoreceptor types yet process color worse than you'd expect?",
        "How does the immortal jellyfish Turritopsis dohrnii revert back into a polyp, and what still kills it?",
        "How do electric eels wire thousands of electrocytes in series for an 800-volt jolt without shocking themselves?",
        "How do hydrothermal vent ecosystems thrive miles underwater in total darkness using chemosynthesis?",
        "How did the natural nuclear fission reactors at Oklo in Gabon run two billion years ago without melting down?",
        "What generates volcanic lightning inside an ash plume, and how does it differ from thunderstorm lightning?",
        "How do seismic P-waves and S-waves reveal that Earth's outer core is liquid while its inner core is solid?",
        "Why did drilling at the Kola Superdeep Borehole stop at 12.2 km, and what surprises did geologists find?",

        // History, Ancient Engineering, Geography & Rabbit Holes
        "How did ancient Persian yakhchals make and store ice in the middle of the desert without electricity?",
        "Why does ancient Roman marine concrete get stronger in saltwater while modern concrete crumbles?",
        "What could the ancient Greek Antikythera mechanism calculate, and how were its gears machined?",
        "How did the Inca build earthquake-proof stone walls without mortar and weave grass bridges for armies?",
        "How did Polynesian wayfinders navigate thousands of miles of open Pacific using only stars, swells, and birds?",
        "Why did hundreds of people in 1518 Strasbourg dance uncontrollably in the streets for weeks?",
        "How did the phantom island of Hy-Brasil stay printed on European nautical charts for over five centuries?",
        "What triggered the 536 AD volcanic winter, and why do historians call it the worst year to be alive?",
        "How did a border surveying mistake let the Republic of Cospaia survive as a microstate for nearly 400 years?",
        "Why did medieval European courts put farm animals and insects on formal legal trial with defense lawyers?",
        "What caused the Late Bronze Age Collapse to wipe out major Mediterranean empires in a single generation?",
        "Why does the Belgium–Netherlands border in Baarle-Hertog zigzag right through living rooms and cafes?",
        "How did Bir Tawil end up as one of the only habitable patches of land on Earth no country wants to claim?",
        "Why do France and Spain legally swap ownership of tiny Pheasant Island back and forth every six months?",
        "How did two islands in the Bering Strait end up three miles apart yet separated by nearly a full day?",
        "Why does the middle of the Sahara Desert have ancient rock art of people swimming with hippos and giraffes?",
        "How did Basque and Hungarian survive as unrelated languages surrounded by Indo-European neighbors?",
        "How does the Canary Islands' whistled language Silbo Gomero carry full conversations miles across ravines?",
        "Why did Renaissance scholars intentionally add silent letters into English words like debt, doubt, and island?",
        "How was the Mycenaean script Linear B cracked without a Rosetta Stone, and why is Linear A still unread?",
        "How did the Inca record censuses and taxes using knotted quipu strings without any written alphabet?",
        "Why was the blue pigment ultramarine once worth more than gold for Renaissance painters?",
        "What makes Stradivarius violins legendary, and can concert violinists spot them in blind tests?",
        "How do we know ancient Greek and Roman marble statues were originally painted in bright colors?",
        "How did a medieval Italian monk invent modern sheet music and the do-re-mi scale for choirs?",

        // Off-Grid Tech, Cooking Chemistry, Psychology & Myth-Busting
        "Why do LiFePO4 solar batteries tolerate deep discharge cycles so much better than lead-acid batteries?",
        "How does an MPPT solar charge controller squeeze more power out of panels than a cheap PWM controller?",
        "Why does bouncing shortwave radio off the ionosphere reach continents away when VHF barely passes the horizon?",
        "How does a hydraulic ram pump lift water uphill using only flowing stream water and zero electricity?",
        "Why can an induction cooktop boil water rapidly in cast iron while leaving a pure aluminum pan stone cold?",
        "How does a rocket mass heater burn twigs so cleanly its exhaust stays cool enough to vent sideways?",
        "What causes galvanic corrosion when joining copper wire to aluminum, and why is it a fire hazard?",
        "How does a mechanical differential let a car's outer wheel spin faster around a corner without snapping the axle?",
        "Why does a pinch of baking soda make sautéing onions brown dramatically faster, and when is it too much?",
        "How does lacto-fermentation preserve cabbage into sauerkraut with just salt while blocking botulism?",
        "Why does resting a seared steak for ten minutes keep more juices inside when you slice it?",
        "What's the chemical difference between caramelization and the Maillard reaction in cooking?",
        "How does nixtamalizing dried corn with slaked lime unlock niacin and turn cornmeal into pliable masa?",
        "Why does tempering chocolate require exact heating and cooling curves for a glossy snap instead of bloom?",
        "How did Abraham Wald's WWII bomber bullet-hole analysis reveal survivorship bias?",
        "Why did a simple tit-for-tat strategy beat complex ruthless algorithms in the iterated prisoner's dilemma?",
        "What is the Zeigarnik effect, and why do unfinished tasks nag your brain more than completed ones?",
        "Why can building an extra shortcut road make everyone's commute slower under Braess's paradox?",
        "How does the IKEA effect explain why people overvalue things they partially built themselves?",
        "Why do groups fall into the Abilene paradox and agree to a plan nobody in the room actually wanted?",
        "Does touching a fallen baby bird really make its parents abandon it because of human scent?",
        "Can cracking your knuckles over decades cause osteoarthritis, and what actually makes the popping sound?",
        "Is it true humans only use ten percent of their brains, or what does neuroimaging actually show?",
    )

    /**
     * Picks [limit] distinct random questions from [CURATED_EXPLORE_QUESTIONS], avoiding any
     * prompts in [exclude] (e.g. currently displayed cards or already-asked questions).
     */
    fun pickRandomQuestions(
        limit: Int = 3,
        exclude: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): List<String> {
        if (limit <= 0) return emptyList()
        val excludedLower = exclude.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val eligible = CURATED_EXPLORE_QUESTIONS.filter { q ->
            q.trim().lowercase(Locale.ROOT) !in excludedLower
        }
        val pool = if (eligible.size >= limit) eligible else CURATED_EXPLORE_QUESTIONS
        return pool.shuffled(random).take(limit)
    }

    private val DEFAULT_MEDICAL_PROMPTS = listOf(
        "How do you recognize and treat hypothermia?",
        "How can I purify drinking water in the field?",
        "First aid steps for a severe burn",
    )

    private val DEFAULT_GENERAL_PROMPTS = listOf(
        "How does penicillin kill bacteria?",
        "How do solar panels generate electricity?",
        "How does celestial navigation work without GPS?",
    )

    private val DEFAULT_REPAIR_PROMPTS = listOf(
        "How do I safely replace a laptop battery?",
        "What tools are needed for phone screen repair?",
        "How do I troubleshoot a laptop that won't boot?",
    )

    private val DEFAULT_TRAVEL_PROMPTS = listOf(
        "What are the best ways to get around Tokyo?",
        "Essential safety tips for traveling offline?",
        "How do I plan a multi-day rail pass route?",
    )

    private val DEFAULT_TECH_PROMPTS = listOf(
        "How does SSH key authentication work?",
        "How do I diagnose high disk I/O on Linux?",
        "What is the difference between TCP and UDP?",
    )

    /**
     * Generates up to [limit] tailored suggestions from recent [sessions] and optional local ZIM
     * related titles, deduplicated against questions the user already asked.
     */
    fun generateOfflineSuggestions(
        sessions: List<ChatSessionRecord>,
        enabledZimLabels: List<String>,
        relatedTitlesProvider: (String) -> List<String> = { emptyList() },
        limit: Int = 3,
    ): List<String> {
        val joinedLabels = enabledZimLabels.joinToString(" ").lowercase(Locale.ROOT)
        val defaults = when {
            joinedLabels.contains("med") || enabledZimLabels.isEmpty() -> DEFAULT_MEDICAL_PROMPTS
            joinedLabels.contains("ifixit") || joinedLabels.contains("repair") -> DEFAULT_REPAIR_PROMPTS
            joinedLabels.contains("voyage") || joinedLabels.contains("travel") -> DEFAULT_TRAVEL_PROMPTS
            joinedLabels.contains("stack") || joinedLabels.contains("devdocs") || joinedLabels.contains("ubuntu") -> DEFAULT_TECH_PROMPTS
            else -> DEFAULT_GENERAL_PROMPTS
        }

        if (sessions.isEmpty()) return defaults.take(limit)

        val recentSessions = sessions.take(5)
        val askedLower = recentSessions
            .flatMap { it.userQuestions }
            .map { it.trim().lowercase(Locale.ROOT) }
            .toSet()

        val results = LinkedHashSet<String>()

        fun tryAdd(candidate: String) {
            if (results.size >= limit) return
            val cleaned = candidate.replace(Regex("\\s+"), " ").trim()
            if (cleaned.length !in 12..78) return
            val lower = cleaned.lowercase(Locale.ROOT)
            if (lower in askedLower) return
            if (results.any { it.equals(cleaned, ignoreCase = true) }) return
            results.add(cleaned)
        }

        // 1. Explore related ZIM articles for the user's most recent main topics
        for (session in recentSessions.take(3)) {
            if (results.size >= limit) break
            val topic = session.summary.mainTopic.trim()
            if (topic.length < 3 || topic.equals("General chat", ignoreCase = true)) continue
            val related = runCatching { relatedTitlesProvider(topic) }.getOrDefault(emptyList())
            val seenTitles = (session.summary.sourcesUsed.map { it.substringAfter(':').trim() } + topic)
                .map { it.lowercase(Locale.ROOT) }
                .toSet()

            for (title in related) {
                val cleanTitle = title.trim()
                if (cleanTitle.length < 3) continue
                if (cleanTitle.lowercase(Locale.ROOT) in seenTitles) continue
                if (cleanTitle.contains("disambiguation", ignoreCase = true)) continue
                tryAdd("What should I know about $cleanTitle?")
                break
            }
        }

        // 2. Follow up on subtopics from recent sessions
        for (session in recentSessions.take(3)) {
            if (results.size >= limit) break
            val topic = session.summary.mainTopic.trim()
            for (sub in session.summary.subtopics) {
                if (results.size >= limit) break
                val cleanSub = sub.trim()
                if (cleanSub.length < 4 || ChatSummaryGenerator.isMetaConversational(cleanSub)) continue
                val prompt = if (cleanSub.length <= 28 && topic.length <= 30) {
                    "How does ${cleanSub.replaceFirstChar { it.lowercase(Locale.ROOT) }} work for ${topic.replaceFirstChar { it.lowercase(Locale.ROOT) }}?"
                } else {
                    "Tell me more about ${cleanSub.replaceFirstChar { it.lowercase(Locale.ROOT) }}"
                }
                tryAdd(prompt)
            }
        }

        // 3. Deeper practical follow-up on the latest topic if we still need items
        recentSessions.firstOrNull()?.summary?.mainTopic?.trim()?.takeIf {
            it.length in 3..38 && !it.equals("General chat", ignoreCase = true)
        }?.let { latestTopic ->
            val lowerTopic = latestTopic.replaceFirstChar { it.lowercase(Locale.ROOT) }
            tryAdd("What are common mistakes to avoid with $lowerTopic?")
            tryAdd("What warning signs or complications relate to $lowerTopic?")
        }

        // 4. Pad with clean defaults if still under limit
        for (fallback in defaults) {
            if (results.size >= limit) break
            tryAdd(fallback)
        }

        return results.take(limit)
    }

    /**
     * Builds a tiny (~40-token) prompt for optional on-device LLM brainstorming based on
     * compact snippets from the user's recent history summaries.
     */
    fun buildLlmSuggestionPrompt(sessions: List<ChatSessionRecord>): String {
        val snippets = sessions.take(3).map { s ->
            val subs = s.summary.subtopics.take(2).joinToString(", ")
            if (subs.isNotEmpty()) "${s.summary.mainTopic} ($subs)" else s.summary.mainTopic
        }.joinToString("; ")

        return "Do not call any tools. Based on these recent topics: $snippets — " +
            "suggest exactly 3 short, practical follow-up questions (each under 60 characters). " +
            "Output ONLY the 3 questions, one per line, with no numbering or bullets."
    }

    /**
     * Extracts up to [limit] clean questions from a short local-model suggestion response.
     */
    fun parseLlmSuggestions(raw: String, limit: Int = 3): List<String> {
        val cleaned = LinkedHashSet<String>()
        for (rawLine in raw.lines()) {
            var line = rawLine.trim()
                .replace(Regex("""^(?:[-*•]+|\d+[.)])\s*"""), "")
                .trim('"', '\'', '`', ' ')
                .replace(Regex("\\s+"), " ")
            if (line.length !in 12..82) continue
            if (line.startsWith("here are", ignoreCase = true) ||
                line.startsWith("sure", ignoreCase = true) ||
                line.startsWith("based on", ignoreCase = true)
            ) {
                continue
            }
            if (!line.endsWith("?")) {
                line = "$line?"
            }
            cleaned.add(line)
            if (cleaned.size >= limit) break
        }
        return cleaned.toList()
    }
}
