package com.dedoom.app

/** What of the partner's new state is said once, in words. Plain Kotlin (no Android), unit-tested in PartnerNewsTest. */
object PartnerNews {
    /** [key]: kept once said, so nothing is said twice. [asks]: it waits for my answer under Needs you. */
    data class Line(val key: String, val text: String, val asks: Boolean)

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
                !EmergencyPenalty.isDenial(b.id) -> "$name: ${b.rule.title.lowercase()} missed. Pick $n penalties."
                w.options.isEmpty() -> "$name: not an emergency. Their penalty list is empty, so there is no penalty."
                else -> "$name: not an emergency. You may pick one penalty."
            }
            out += Line("b:${b.id}:${b.status}", text, true)
        }
        for (b in appeals) out += Line("a:${b.id}:${b.appealAt}", "$name appealed: “${b.appeal}”", true)
        for (r in requests) if (!r.instant) out += Line(
            "r:${r.id}",
            if (r.isMoreTime) "$name asks for ${r.minutes} more min: ${r.label}. Locked until you answer." else "$name asks: ${r.kind.title.lowercase()} (“${r.reason}”)",
            true,
        )
        val judge = requests.map { it.id }.toSet()
        for (r in w.requests) if (r.status == RStatus.AUTO || r.instant) out += Line(
            "i:${r.id}",
            if (r.kind == RKind.SICK) "$name took a sick day: “${r.reason}”" else "$name used an emergency unlock (${r.minutes} min): “${r.reason}”",
            r.id in judge,
        )
        for (t in w.overrides) out += Line("o:$t", "An emergency call from ${Roles.PARTNER_MID} got through at ${time(t)}.", false)
        return out.filter { it.key !in seen }
    }
}
