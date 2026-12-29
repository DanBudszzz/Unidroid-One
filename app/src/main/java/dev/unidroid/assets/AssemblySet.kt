package dev.unidroid.assets

/** The classes of a game's .NET assemblies, by full name. */
class AssemblySet(assemblies: List<DotNetMeta>) {
    private val byName = HashMap<String, Pair<DotNetMeta, DotNetMeta.TypeDef>>()
    init {
        for (m in assemblies) for (t in m.types) byName.putIfAbsent(m.fullName(t), m to t)
    }
    fun find(fullName: String) = byName[fullName]
    fun findByShortName(name: String) = byName.entries.firstOrNull { it.key == name || it.key.endsWith(".$name") || it.key.endsWith("/$name") }?.value
}
