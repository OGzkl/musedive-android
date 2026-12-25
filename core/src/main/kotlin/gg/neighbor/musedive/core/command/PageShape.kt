package gg.neighbor.musedive.core.command

/** A change detector only. A matching shape never identifies a person or proves success. */
internal data class PageShape(val pkg: String, val window: Int, val keys: Set<String>) {
    fun compatible(other: PageShape?): Boolean {
        if (other == null || pkg != other.pkg || window != other.window || keys.isEmpty()) return false
        return keys.intersect(other.keys).size >= .80 * keys.union(other.keys).size
    }
    companion object {
        fun from(pkg: String, window: Int, items: List<ScreenItem>) = PageShape(pkg, window,
            items.filterNot { it.password }.mapTo(mutableSetOf()) {
                val kind = it.resourceId ?: it.role ?: "node"
                "$kind/${it.editable}/${it.enabled}/${it.column ?: -1}"
            })
    }
}
