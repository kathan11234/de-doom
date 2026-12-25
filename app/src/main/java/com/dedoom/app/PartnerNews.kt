package com.dedoom.app

/** What of the partner's new state is said once, in words. Plain Kotlin (no Android), unit-tested in PartnerNewsTest. */
object PartnerNews {
    /** [key]: kept once said, so nothing is said twice. [request]: it waits for my answer, by its key in [Needs.open]. */
    data class Line(val key: String, val title: String, val text: String, val request: String? = null) {
        val asks: Boolean get() = request != null
    }

    /**
     * The lines not in [seen] yet. [breaks], [appeals], [requests]: the partner's things waiting for me. An
     * emergency unlock that already opened their phone is one line, that they used it: nobody is asking for it.
     */
    fun lines(w: Wire, breaks: List<Break>, appeals: List<Break>, requests: List<Request>, seen: Set<String>, time: (Long) -> String): List<Line> {
        val name = Roles.PARTNER
        val out = ArrayList<Line>()
        for (b in breaks) {
            val n = EmergencyPenalty.limit(b.id, b.needed)
            val text = when {
                !EmergencyPenalty.isDenial(b.id) -> "$name: ${RulesCore.headline(b).lowercase()}." + when {
                    w.options.isEmpty() -> " Their penalty list is empty."
                    b.repick > 0 -> " What you picked is no longer on their list. Pick again."
                    else -> " Pick up to $n ${if (n == 1) "penalty" else "penalties"}."
                }
                w.options.isEmpty() -> "$name: not an emergency. Their penalty list is empty, so there is no penalty."
                else -> "$name: not an emergency. You may pick one penalty."
            }
            val title = if (w.options.isEmpty()) "Rule broken" else if (n == 1) "Pick a penalty" else "Pick up to $n penalties"
            out += Line("b:${b.id}:${b.status}" + if (b.repick > 0) ":${b.repick}" else "", title, text, "b:${b.id}")
        }
        for (b in appeals) out += Line("a:${b.id}:${b.appealAt}", "Appeal to answer", "$name appealed: “${b.appeal}”", "a:${b.id}")
        for (r in requests) if (!r.instant) out += Line(
            "r:${r.id}",
            if (r.isMoreTime) "More time asked" else "${r.kind.title} asked",
            if (r.isMoreTime) "$name asks for ${r.minutes} more min: ${r.label}. Locked until you answer." else "$name asks: ${r.kind.title.lowercase()} (“${r.reason}”)",
            "r:${r.id}",
        )
        val judge = requests.map { it.id }.toSet()
        for (r in w.requests) if (r.status == RStatus.AUTO || r.instant) out += Line(
            "i:${r.id}",
            r.kind.title,
            if (r.kind == RKind.SICK) "$name took a sick day: “${r.reason}”" else "$name used an emergency unlock (${r.minutes} min): “${r.reason}”",
            if (r.id in judge) "r:${r.id}" else null,
        )
        for (t in w.overrides) out += Line("o:$t", "Emergency call", "An emergency call from ${Roles.PARTNER_MID} got through at ${time(t)}.")
        return out.filter { it.key !in seen }
    }
}
