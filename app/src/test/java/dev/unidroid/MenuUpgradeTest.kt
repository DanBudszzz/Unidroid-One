package dev.unidroid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree
import dev.unidroid.hybrid.MenuUpgrade
import org.junit.Assert.*
import org.junit.Test

/** Menus and style sheets as Unity 6.3 stores them, and what the engine has to find in their place. */
class MenuUpgradeTest {
    private val none = object : TypeTree.References { override val old = false; override fun fields(cls: String, namespace: String, assembly: String): TypeTree? = null }
    private val base = listOf(TreeNode("MonoBehaviour", "Base", 0, -1), TreeNode("UInt8", "m_Enabled", 1, 1, meta = 0x4101))
    private fun tree(t: List<TreeNode>, r: TypeTree.References? = null) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }, r)
    private fun bytes(t: List<TreeNode>, m: Map<String, Any?>, r: TypeTree.References? = null) = BinOut().also { tree(t, r).write(m, it) }.toByteArray()
    private fun upgrade(r: TypeTree.References? = null) = MenuUpgrade({ r ?: none }) { mapOf(7 to "BackgroundSize", 8 to "UnityFontStyleAndWeight", 9 to "PaddingLeft") }
    @Suppress("UNCHECKED_CAST") private fun at(v: Any?, vararg path: Any): Any? = path.fold(v) { a, k -> if (k is Int) (a as List<*>)[k] else (a as Map<String, Any?>)[k] }

    private val values = "  StyleValueHandle[] m_Values\n   int m_ValueType\n   int valueIndex\n"
    private val selectors = " StyleComplexSelector[] m_ComplexSelectors\n  int m_Specificity\n  StyleSelector[] m_Selectors\n   StyleSelectorPart[] m_Parts\n    string m_Value\n    int m_Type\n   int m_PreviousRelationship\n  int ruleIndex\n"
    private val newSheet = MenuUpgrade.own(base, "StyleRule[] m_Rules\n$selectors StyleProperty[] m_Properties\n  int m_Id\n  string m_CustomName\n  int m_Line\n$values int line\n" +
        "ResourcePath[] resourcePaths\n int pathIndex\n int subAssetNameIndex\nDimension[] dimensions\n int unit\n float value\nstring[] strings")
    private fun part(value: String, type: Int) = mapOf("m_Value" to value, "m_Type" to type)
    private fun value(type: Int, index: Int) = mapOf("m_ValueType" to type, "valueIndex" to index)

    @Test fun aStyleSheetGetsItsFlatListsBack() {
        val before = mapOf("m_Rules" to listOf(
            mapOf("m_Properties" to listOf(mapOf("m_Id" to 9, "m_Values" to listOf(value(3, 0))))),
            mapOf("m_ComplexSelectors" to listOf(mapOf("m_Specificity" to 0, "m_Selectors" to listOf(mapOf("m_Parts" to listOf(part("Menu", 6), part("big", 3))), mapOf("m_Parts" to listOf(part("Button", 2), part("hover", 4)))))),
                "m_Properties" to listOf(mapOf("m_Id" to 8, "m_Values" to listOf(value(7, 0))), mapOf("m_Id" to -1, "m_CustomName" to "--mine", "m_Values" to listOf(value(5, 1)))))),
            "resourcePaths" to listOf(mapOf("pathIndex" to 0), mapOf("pathIndex" to 1)), "dimensions" to listOf(mapOf("unit" to 1, "value" to 4f)), "strings" to listOf("bold", "Icons/back"))
        val u = upgrade(); val to = u.layout(newSheet)!!; val b = Bin(u.rewrite(newSheet)!!(1, bytes(newSheet, before)), 0, false)
        val made = tree(to).read(b); assertEquals(b.buf.size, b.pos)
        assertEquals(1, (made["m_ComplexSelectors"] as List<*>).size)
        assertEquals("belongs to the second rule", 1, at(made, "m_ComplexSelectors", 0, "ruleIndex"))
        assertEquals("a name, a class, a state and a kind", 1 + 100 + 10 + 10 + 1, at(made, "m_ComplexSelectors", 0, "m_Specificity"))
        assertEquals("padding-left", at(made, "m_Rules", 0, "m_Properties", 0, "m_Name"))
        assertEquals("-unity-font-style", at(made, "m_Rules", 1, "m_Properties", 0, "m_Name"))
        assertEquals("--mine", at(made, "m_Rules", 1, "m_Properties", 1, "m_Name"))
        assertEquals("a resource's path is among the texts again", "Icons/back", at(made, "strings", at(made, "m_Rules", 1, "m_Properties", 1, "m_Values", 0, "valueIndex") as Int))
    }

    @Test fun howAPictureFillsItsElementHasItsOldName() {
        fun mode(vararg values: Map<String, Any?>): Any? {
            val u = upgrade(); val sheet = mapOf("m_Rules" to listOf(mapOf("m_Properties" to listOf(mapOf("m_Id" to 7, "m_Values" to values.toList())))), "dimensions" to listOf(mapOf("unit" to 2, "value" to 100f), mapOf("unit" to 1, "value" to 30f)), "strings" to listOf("x"))
            val made = tree(u.layout(newSheet)!!).read(Bin(u.rewrite(newSheet)!!(1, bytes(newSheet, sheet)), 0, false)); val p = at(made, "m_Rules", 0, "m_Properties", 0)
            return if (at(p, "m_Name") == "-unity-background-scale-mode") at(made, "strings", at(p, "m_Values", 0, "valueIndex") as Int) else at(p, "m_Name")
        }
        assertEquals("scale-and-crop", mode(value(1, 8))); assertEquals("scale-to-fit", mode(value(1, 9)))
        assertEquals("stretch-to-fill", mode(value(3, 0), value(3, 0)))
        assertEquals("a size in pixels has no old name", "background-size", mode(value(3, 1), value(3, 1)))
    }

    @Test fun aMenuBecomesAListOfElements() {
        val element = MenuUpgrade.own(listOf(TreeNode("VisualElementAsset", "Base", 0, -1)), "string m_FullTypeName\nint m_Id\nUxmlProperty[] m_Properties\n string name\n string value\nint m_RuleIndex\nstring[] m_Classes").toMutableList()
        element += listOf(TreeNode("UxmlAsset", "m_Children", 1, -1), TreeNode("Array", "Array", 2, -1, typeFlags = 1), TreeNode("int", "size", 3, 4), TreeNode("managedRefArrayItem", "data", 3, 8), TreeNode("SInt64", "rid", 4, 8))
        val template = element + MenuUpgrade.own(listOf(TreeNode("x", "Base", 0, -1)), "string m_TemplateAlias").drop(1)
        val known = object : TypeTree.References { override val old = false; override fun fields(cls: String, namespace: String, assembly: String) = when (cls) { "VisualElementAsset" -> tree(element, this); "TemplateAsset" -> tree(template, this); else -> null } }
        val menu = MenuUpgrade.own(base, "PPtr<\$StyleSheet> inlineSheet") + listOf(TreeNode("managedReference", "m_VisualTree", 1, 8), TreeNode("SInt64", "rid", 2, 8)) + MenuUpgrade.own(listOf(TreeNode("x", "Base", 0, -1)), "int m_ContentHash").drop(1) + TreeNode("ManagedReferencesRegistry", "references", 1, -1)
        fun entry(rid: Long, cls: String, data: Map<String, Any?>) = mapOf("rid" to rid, "type" to mapOf("class" to cls, "ns" to "UnityEngine.UIElements", "asm" to "UnityEngine.UIElementsModule"), "data" to data)
        fun kids(vararg rid: Long) = rid.map { mapOf("rid" to it) }
        val before = mapOf("m_VisualTree" to mapOf("rid" to 10L), "m_ContentHash" to 5, "references" to mapOf("version" to 2, "RefIds" to listOf(
            entry(12, "VisualElementAsset", mapOf("m_FullTypeName" to "Game.Dial", "m_Id" to 77, "m_Properties" to listOf(mapOf("name" to "text", "value" to "Go"), mapOf("name" to "picking-mode", "value" to "Ignore")), "m_Classes" to listOf("big"))),
            entry(11, "TemplateAsset", mapOf("m_FullTypeName" to "UnityEngine.UIElements.Instance", "m_Id" to 66, "m_TemplateAlias" to "Slot")),
            entry(10, "VisualElementAsset", mapOf("m_FullTypeName" to "UnityEngine.UIElements.UXML", "m_Id" to 55, "m_RuleIndex" to -1, "m_Children" to kids(12, 11))))))
        val u = upgrade(known); val made = tree(u.layout(menu)!!).read(Bin(u.rewrite(menu)!!(1, bytes(menu, before, known)), 0, false))
        val all = (made["m_VisualElementAssets"] as List<*>) + (made["m_TemplateAssets"] as List<*>)
        assertEquals(listOf("UnityEngine.UIElements.UXML", "Game.Dial", "UnityEngine.UIElements.Instance"), all.map { at(it, "m_FullTypeName") })
        assertEquals(listOf(0, 55, 55), all.map { at(it, "m_ParentId") }); assertEquals(listOf(0, 1, 2), all.map { at(it, "m_OrderInDocument") })
        assertEquals(listOf("text", "Go", "picking-mode", "Ignore"), at(all[1], "m_Properties")); assertEquals("Go", at(all[1], "m_Text")); assertEquals(1, at(all[1], "m_PickingMode"))
        assertEquals(listOf("template", "Slot"), at(all[2], "m_Properties")); assertEquals(5, made["m_ContentHash"])
        assertEquals(setOf("Game.Dial", "UnityEngine.UIElements.Instance", "UnityEngine.UIElements.UXML"), u.elements.toSet())
    }

    @Test fun otherScriptsStayAsTheyAre() { val t = MenuUpgrade.own(base, "int lives"); assertNull(upgrade().layout(t)); assertNull(upgrade().rewrite(t)) }
}
