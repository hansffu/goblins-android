package io.github.hansffu.goblins.domain

data class HomeRow(val goblin: Goblin, val questions: Int, val requests: Int, val unread: Boolean) {
    val question get() = questions > 0
    val request get() = requests > 0
}
data class HomeProject(val host: ServerEntry, val path: ItemId?, val rows: List<HomeRow>)
data class HomeRaid(val raid: Raid, val host: ServerEntry, val members: Int, val projects: List<HomeProject>)

class Home(overview: Overview) {
    val raids: List<HomeRaid>
    val independent: List<HomeProject>

    init {
        val sections = mutableListOf<HomeRaid>()
        val outside = mutableListOf<HomeProject>()
        for (host in overview.connected) {
            val instance = checkNotNull(host.live).instance
            val queued = host.waiting.mapNotNull { it.conversation?.id }.toSet()
            val unread = host.conversations.filter { it.unread && it.id !in queued }.map { it.goblin }.toSet()
            val waiting = host.waiting.groupBy { it.goblin.id }

            fun projects(members: List<Goblin>) = members.groupBy { it.project }.map { (path, group) ->
                HomeProject(host.entry, path, group.map { goblin ->
                    val items = waiting[goblin.id].orEmpty()
                    HomeRow(goblin, items.count { it.conversation != null },
                        items.count { it.request != null }, goblin.id in unread)
                })
            }

            // The pinned daemon allocates IDs monotonically within one instance.
            // Use the suffix for ordering only. Never compare counters across Hosts.
            fun order(id: ItemId, kind: String): ULong {
                val prefix = "$instance-$kind"
                if (!id.remote.startsWith(prefix)) return ULong.MAX_VALUE
                return id.remote.removePrefix(prefix).toULongOrNull() ?: ULong.MAX_VALUE
            }

            val groups = host.goblins.values.sortedWith(compareBy({ order(it.id, "s") }, { it.id.remote }))
                .groupBy { it.raid?.id }
            val raidIds = groups.keys.filterNotNull().sortedWith(compareBy({ order(it, "raid") }, { it.remote }))
            for (id in raidIds) {
                val members = groups.getValue(id)
                val raid = checkNotNull(members.first().raid)
                sections += HomeRaid(raid, host.entry, raid.memberCount ?: members.size, projects(members))
            }
            outside += projects(groups[null].orEmpty())
        }
        raids = sections
        independent = outside
    }
}
