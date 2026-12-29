package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree

/**
 * Menus made with UI Toolkit. Since Unity 6.3 a menu is a tree of objects that point at each other, and a style sheet keeps
 * its selectors with each rule and its properties as numbers. The engine knows flat lists and names; it finds none of them
 * in such data and shows an empty menu. Both are rewritten here, and in all newer sheets the few properties the engine has
 * under another name.
 */
class MenuUpgrade(
    /** Reads the objects behind [SerializeReference] fields. */
    private val references: () -> TypeTree.References,
    /** The numbers of the style properties in the game's Unity version, by name in its code (BackgroundColor = 458752). */
    properties: () -> Map<Int, String>,
) {
    private val names by lazy { properties().mapValues { cssName(it.value) } }

    /** The engine's layout for a script with the layout [t]; null for all scripts that need nothing from here. */
    fun layout(t: List<TreeNode>): List<TreeNode>? = when {
        isMenu(t) -> own(t, MENU)
        isNewSheet(t) -> own(t, SHEET)
        else -> null
    }
    /** Rewrites an object of that script. */
    fun rewrite(t: List<TreeNode>): ((Long, ByteArray) -> ByteArray)? {
        if (!isMenu(t) && !isSheet(t)) return null
        val to = tree(layout(t) ?: t); val new = isNewSheet(t)
        return { _, bytes ->
            val b = Bin(bytes, 0, false); val read = tree(t, references()).read(b)
            check(b.pos == bytes.size) { "menu not understood (${b.pos} of ${bytes.size} bytes)" }
            val made = if (isMenu(t)) menu(read) else sheet(if (new) flat(read) else read)
            if (made === read) bytes else BinOut().also { to.write(made, it) }.toByteArray()
        }
    }

    /** The kinds of element the menus seen so far are made of: the engine makes them by name and has to be given those it lacks. */
    val elements = sortedSetOf<String>()
    /** Menus in the form the engine knows are only looked at. */
    fun isOldMenu(t: List<TreeNode>) = t.any { it.level == 1 && it.name == "m_VisualElementAssets" }
    fun look(t: List<TreeNode>, bytes: ByteArray) {
        val read = runCatching { tree(t, references()).read(Bin(bytes, 0, false)) }.getOrNull() ?: return
        for (e in list(read["m_VisualElementAssets"])) (map(e)["m_FullTypeName"] as? String)?.let { elements += it }
    }

    private fun isMenu(t: List<TreeNode>) = t.any { it.level == 1 && it.name == "m_VisualTree" && it.type == "managedReference" }
    private fun isSheet(t: List<TreeNode>) = t.any { it.level == 1 && it.name == "m_Rules" && it.type == "StyleRule" }
    private fun isNewSheet(t: List<TreeNode>) = isSheet(t) && t.any { it.level == 4 && it.name == "m_ComplexSelectors" }

    // ---- menus: every element with its number, its parent's and its place in the document ----

    private fun menu(m: Map<String, Any?>): Map<String, Any?> {
        val all = list(map(m["references"])["RefIds"]).associate { map(it)["rid"] to map(it) }
        val found = ArrayList<Any?>(); val templates = ArrayList<Any?>(); var order = 0
        val seen = HashSet<Any?>()
        fun visit(rid: Any?, parent: Any?) {
            val e = all[rid] ?: return; val d = map(e["data"]); if (d.isEmpty() || !seen.add(rid)) return
            val given = list(d["m_Properties"]).map(::map)
            fun value(n: String) = given.firstOrNull { it["name"] == n }?.get("value") as? String
            val out = LinkedHashMap(d); val template = map(e["type"])["class"] == "TemplateAsset"
            out["m_Name"] = value("name") ?: ""; out["m_Text"] = value("text") ?: ""
            out["m_PickingMode"] = if (value("picking-mode").equals("Ignore", true)) 1 else 0
            out["m_ParentId"] = parent; out["m_OrderInDocument"] = order++
            out["m_Properties"] = given.flatMap { listOf(it["name"], it["value"]) } +
                if (template && value("template") == null) listOf("template", d["m_TemplateAlias"]) else emptyList()
            (if (template) templates else found) += out
            (d["m_FullTypeName"] as? String)?.let { elements += it }
            for (c in list(d["m_Children"])) visit(map(c)["rid"], d["m_Id"])
        }
        visit(map(m["m_VisualTree"])["rid"], 0)
        return m + mapOf("m_VisualElementAssets" to found, "m_TemplateAssets" to templates)
    }

    // ---- style sheets ----

    private fun flat(m: Map<String, Any?>): Map<String, Any?> {
        val selectors = ArrayList<Any?>()
        // Unity 6.4 keeps the paths of resources apart from the other texts, as (path, name in it)
        val paths = (m["resourcePaths"] as? List<*>)?.map { (map(it)["pathIndex"] as? Number)?.toInt() ?: -1 }
        val rules = list(m["m_Rules"]).mapIndexed { i, r ->
            for (s in list(map(r)["m_ComplexSelectors"])) selectors += map(s) + mapOf("ruleIndex" to i, "m_Specificity" to specificity(list(map(s)["m_Selectors"]).flatMap { list(map(it)["m_Parts"]) }.map { (map(it)["m_Type"] as Number).toInt() }))
            map(r) + mapOf("m_Properties" to list(map(r)["m_Properties"]).map { p ->
                val id = (map(p)["m_Id"] as Number).toInt(); val own = map(p)["m_CustomName"] as? String
                map(p) + mapOf("m_Name" to (own?.takeIf { it.isNotEmpty() } ?: names[id] ?: "unknown-$id"), "m_Values" to
                    if (paths == null) map(p)["m_Values"] else list(map(p)["m_Values"]).map { v -> if (type(v) == RESOURCE) map(v) + mapOf("valueIndex" to (paths.getOrNull(index(v)) ?: -1)) else v })
            })
        }
        return m + mapOf("m_Rules" to rules, "m_ComplexSelectors" to selectors)
    }

    /** How a picture fills its element is "background-size" since Unity 2022.2, and was "-unity-background-scale-mode" before. */
    private fun sheet(m: Map<String, Any?>): Map<String, Any?> {
        val texts = list(m["strings"]).toMutableList(); val floats = list(m["dimensions"]); var changed = false
        fun text(s: String): Int { val at = texts.indexOf(s); if (at >= 0) return at; texts += s; return texts.size - 1 }
        val rules = list(m["m_Rules"]).map { r ->
            map(r) + mapOf("m_Properties" to list(map(r)["m_Properties"]).map { p ->
                val values = list(map(p)["m_Values"])
                val mode = if (map(p)["m_Name"] != "background-size" || values.isEmpty()) null else when (type(values[0])) {
                    KEYWORD -> when (index(values[0])) { COVER -> "scale-and-crop"; CONTAIN -> "scale-to-fit"; else -> null }
                    ENUM -> when (texts.getOrNull(index(values[0]))) { "cover" -> "scale-and-crop"; "contain" -> "scale-to-fit"; else -> null }
                    DIMENSION -> if (values.all { v -> type(v) == DIMENSION && map(floats.getOrNull(index(v))).let { (it["value"] as? Number)?.toFloat() == 100f && (it["unit"] as? Number)?.toInt() == PERCENT } }) "stretch-to-fill" else null
                    else -> null
                }
                if (mode == null) p else { changed = true; map(p) + mapOf("m_Name" to "-unity-background-scale-mode", "m_Values" to listOf(mapOf("m_ValueType" to ENUM, "valueIndex" to text(mode)))) }
            })
        }
        return if (changed || m.containsKey("m_ComplexSelectors")) m + mapOf("m_Rules" to rules, "strings" to texts) else m
    }

    companion object {
        private const val KEYWORD = 1; private const val DIMENSION = 3; private const val RESOURCE = 5; private const val ENUM = 7   // StyleValueType
        private const val COVER = 8; private const val CONTAIN = 9                                                               // StyleValueKeyword
        private const val PERCENT = 2                                                                                             // Dimension.Unit

        /** BackgroundColor -> background-color, UnityFont -> -unity-font. */
        fun cssName(property: String): String {
            if (property == "UnityFontStyleAndWeight") return "-unity-font-style"
            val s = property.replace(Regex("(?<!^)([A-Z])"), "-$1").lowercase()
            return if (property.startsWith("Unity")) "-$s" else s
        }
        /** Which of two rules wins, counted as Unity does: names before classes and states before kinds of element. */
        fun specificity(parts: List<Int>): Int = 1 + parts.sumOf { when (it) { 6 -> 100; 3, 4 -> 10; 2 -> 1; else -> 0 }.toInt() }

        @Suppress("UNCHECKED_CAST") private fun map(v: Any?) = v as? Map<String, Any?> ?: emptyMap()
        private fun list(v: Any?) = v as? List<*> ?: emptyList<Any?>()
        private fun type(v: Any?) = (map(v)["m_ValueType"] as? Number)?.toInt() ?: -1
        private fun index(v: Any?) = (map(v)["valueIndex"] as? Number)?.toInt() ?: -1
        private fun tree(t: List<TreeNode>, references: TypeTree.References? = null) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }, references)

        /** What every script starts with, as in the game's layout, then [fields]: one a line, deeper ones indented, "[]" for a list. */
        fun own(t: List<TreeNode>, fields: String): List<TreeNode> {
            val out = t.takeWhile { it.level == 0 || it.name in BASE || it.level > 1 }.toMutableList()
            val lines = fields.trim('\n').lines(); var i = 0
            fun size(from: Int): Int = (from + 1 until out.size).filter { out[it].level == out[from].level + 1 }.map { out[it].byteSize }.let { s -> if (s.all { it >= 0 }) s.sum() else -1 }
            fun close(from: Int) { out[from].byteSize = size(from); if ((from + 1 until out.size).any { out[it].meta and 0xC000 != 0 }) out[from].meta = out[from].meta or 0x8000 }
            fun value(type: String, name: String, level: Int, inside: () -> Unit) {
                val at = out.size
                when {
                    type == "string" -> {
                        out += TreeNode("string", name, level, -1, meta = 0x8000); out += TreeNode("Array", "Array", level + 1, -1, typeFlags = 1, meta = 0x4001)
                        out += TreeNode("int", "size", level + 2, 4, meta = 1); out += TreeNode("char", "data", level + 2, 1, meta = 1)
                    }
                    type.startsWith("PPtr<") -> { out += TreeNode(type, name, level, 12); out += TreeNode("int", "m_FileID", level + 1, 4, meta = 0x800001); out += TreeNode("SInt64", "m_PathID", level + 1, 8, meta = 0x800001) }
                    type == "ColorRGBA" -> { out += TreeNode(type, name, level, 16, meta = 0x200000); for (c in "rgba") out += TreeNode("float", c.toString(), level + 1, 4, meta = 0x200001) }
                    type == "UInt8" -> out += TreeNode(type, name, level, 1, meta = 0x4100)
                    type == "int" || type == "float" -> out += TreeNode(type, name, level, 4)
                    else -> { out += TreeNode(type, name, level, -1); inside(); close(at) }
                }
            }
            fun depth(k: Int) = lines[k].length - lines[k].trimStart().length
            fun fieldsAt(d: Int, level: Int) {
                while (i < lines.size && depth(i) == d) {
                    val (type, name) = lines[i++].trim().split(' '); val start = i
                    if (!type.endsWith("[]")) { value(type, name, level) { fieldsAt(d + 1, level + 1) }; continue }
                    val item = type.dropLast(2); val at = out.size; val simple = item in setOf("float", "string", "ColorRGBA")
                    out += TreeNode(if (simple || item.startsWith("PPtr<")) "vector" else item, name, level, -1)
                    out += TreeNode("Array", "Array", level + 1, -1, typeFlags = 1, meta = if (simple) 0x4000 else 0); out += TreeNode("int", "size", level + 2, 4)
                    i = start; value(item, "data", level + 2) { fieldsAt(d + 1, level + 3) }
                    close(at + 1); out[at + 1].byteSize = -1; close(at)
                }
            }
            fieldsAt(0, 1)
            return out
        }
        private val BASE = setOf("m_GameObject", "m_Enabled", "m_Script", "m_Name")

        // the engine's own layouts (Unity 2021.3)
        const val SHEET = """
UInt8 m_ImportedWithErrors
UInt8 m_ImportedWithWarnings
StyleRule[] m_Rules
 StyleProperty[] m_Properties
  string m_Name
  int m_Line
  StyleValueHandle[] m_Values
   int m_ValueType
   int valueIndex
 int line
StyleComplexSelector[] m_ComplexSelectors
 int m_Specificity
 StyleSelector[] m_Selectors
  StyleSelectorPart[] m_Parts
   string m_Value
   int m_Type
  int m_PreviousRelationship
 int ruleIndex
float[] floats
Dimension[] dimensions
 int unit
 float value
ColorRGBA[] colors
string[] strings
PPtr<${'$'}Object>[] assets
ImportStruct[] imports
 PPtr<${'$'}StyleSheet> styleSheet
 string[] mediaQueries
PPtr<${'$'}StyleSheet>[] m_FlattenedImportedStyleSheets
int m_ContentHash
ScalableImage[] scalableImages
 PPtr<${'$'}Texture2D> normalImage
 PPtr<${'$'}Texture2D> highResolutionImage
"""
        private const val ELEMENT = """
 string m_Name
 int m_Id
 int m_OrderInDocument
 int m_ParentId
 int m_RuleIndex
 string m_Text
 int m_PickingMode
 string m_FullTypeName
 string[] m_Classes
 string[] m_StylesheetPaths
 PPtr<${'$'}StyleSheet>[] m_Stylesheets
 string[] m_Properties"""
        const val MENU = """
UInt8 m_ImportedWithErrors
UInt8 m_ImportedWithWarnings
UsingEntry[] m_Usings
 string alias
 string path
 PPtr<${'$'}VisualTreeAsset> asset
PPtr<${'$'}StyleSheet> inlineSheet
VisualElementAsset[] m_VisualElementAssets$ELEMENT
TemplateAsset[] m_TemplateAssets$ELEMENT
 string m_TemplateAlias
 AttributeOverride[] m_AttributeOverrides
  string m_ElementName
  string m_AttributeName
  string m_Value
 SlotUsageEntry[] m_SlotUsages
  string slotName
  int assetId
SlotDefinition[] m_Slots
 string name
 int insertionPointId
int m_ContentContainerId
int m_ContentHash
"""
    }
}
