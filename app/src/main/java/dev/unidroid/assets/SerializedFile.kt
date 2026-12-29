package dev.unidroid.assets

/**
 * Object table of a Unity SerializedFile (format 9+): which assets a data
 * file contains, their type (Unity class ID), and where their bytes are.
 * Only the metadata section is needed, so callers pass the file's head.
 */
class SerializedFile(
    val format: Int,
    val unityVersion: String,
    val platform: Int,
    val hasTypeTrees: Boolean,
    val objects: List<Obj>,
    val bigEndianData: Boolean,
    /** Script reference (file index, path id) per script type index (MonoBehaviour class lookup). */
    val scriptTypes: List<Pair<Int, Long>> = emptyList(),
    /** Paths of the files this one references (file index i -> externals[i - 1]). */
    val externals: List<String> = emptyList(),
    /** Field layout per type index, when the file carries type trees (asset bundles usually do). */
    val typeTrees: List<TypeTree?> = emptyList(),
) {
    /** [scriptIndex] is the MonoBehaviour's script type index, or -1. */
    class Obj(val pathId: Long, val offset: Long, val size: Long, val classId: Int, val scriptIndex: Int = -1, val typeIndex: Int = -1)

    fun tree(o: Obj): TypeTree? = typeTrees.getOrNull(o.typeIndex)

    /** Reads an object's fields using its type tree. [data] holds the whole file. */
    fun read(data: ByteArray, o: Obj): Map<String, Any?>? {
        val t = tree(o) ?: return null
        return t.read(Bin(data, o.offset.toInt(), bigEndianData))
    }

    companion object {
        /** Bytes of the file needed to parse the metadata (header + metadata size). */
        fun metadataLength(head: ByteArray): Int? {
            if (head.size < 20) return null
            val b = Bin(head, 0, true)
            val metaSize = b.u32()
            b.u32()
            val format = b.i32()
            if (format < 9 || format > 64) return null
            if (format >= 22) {
                if (head.size < 48) return null
                b.pos = 20
                val m = b.u32()
                return (48 + m).toInt()
            }
            return (20 + metaSize).toInt()
        }

        fun parse(data: ByteArray): SerializedFile {
            val b = Bin(data, 0, true)
            b.u32()                       // metadata size (old header)
            b.u32()                       // file size (old header)
            val format = b.i32()
            var dataOffset = b.u32()
            val endian = data[16].toInt()
            b.pos = 20
            if (format >= 22) {
                b.u32(); b.i64()
                dataOffset = b.i64()
                b.i64()
            }
            b.bigEndian = endian == 1
            val version = if (format >= 7) b.cstr() else ""
            val platform = if (format >= 8) b.i32() else -1
            val typeTrees = if (format >= 13) b.bool() else true

            val trees = ArrayList<TypeTree?>()
            val classIds = ArrayList<Int>()
            val scriptIdx = ArrayList<Int>()
            val typeCount = b.i32()
            require(typeCount in 0..100000) { "bad type count $typeCount" }
            repeat(typeCount) {
                val classId = b.i32()
                if (format >= 16) b.u8()           // stripped
                scriptIdx += if (format >= 17) b.i16() else -1
                if (format >= 13) {
                    if ((format < 16 && classId < 0) || (format >= 16 && classId == 114)) b.skip(16) // script id
                    b.skip(16)                     // old type hash
                }
                if (typeTrees) {
                    require(format >= 12 || format == 10) { "legacy type trees not supported" }
                    val nodes = b.i32()
                    val strBytes = b.i32()
                    val start = b.pos
                    trees += runCatching { TypeTree.parse(Bin(data, start, b.bigEndian), nodes, strBytes, format >= 19) }.getOrNull()
                    b.pos = start + nodes * (if (format >= 19) 32 else 24) + strBytes
                    if (format >= 21) b.skip(4 * b.i32())   // type dependencies
                } else trees += null
                classIds += classId
            }
            if (format in 7..13) b.i32()             // big id enabled

            val objCount = b.i32()
            require(objCount in 0..10_000_000) { "bad object count $objCount" }
            val objs = ArrayList<Obj>(objCount)
            repeat(objCount) {
                if (format >= 14) b.align(4)
                val pathId = if (format >= 14) b.i64() else b.i32().toLong()
                val start = (if (format >= 22) b.i64() else b.u32()) + dataOffset
                val size = b.u32()
                val typeId = b.i32()
                var classId = if (format >= 16) classIds.getOrElse(typeId) { -1 } else typeId
                var sIdx = if (format >= 17) scriptIdx.getOrElse(typeId) { -1 } else -1
                if (format < 16) classId = b.u16()
                if (format < 11) b.u16()
                if (format in 11..16) sIdx = b.i16()
                if (format == 15 || format == 16) b.u8()
                objs += Obj(pathId, start, size, classId, sIdx, if (format >= 16) typeId else -1)
            }
            // Script types and external file references (optional: older/odd files just skip this).
            val scripts = ArrayList<Pair<Int, Long>>()
            val externals = ArrayList<String>()
            runCatching {
                if (format >= 11) {
                    repeat(b.i32()) {
                        val fileIndex = b.i32()
                        val id = if (format >= 14) { b.align(4); b.i64() } else b.i32().toLong()
                        scripts += fileIndex to id
                    }
                }
                repeat(b.i32()) {
                    if (format >= 6) b.cstr()
                    if (format >= 5) { b.skip(16); b.i32() }
                    externals += b.cstr()
                }
            }
            return SerializedFile(format, version, platform, typeTrees, objs, endian == 1, scripts, externals, trees)
        }

        val CLASS_NAMES = mapOf(
            1 to "GameObject", 4 to "Transform", 21 to "Material", 28 to "Texture2D", 43 to "Mesh",
            48 to "Shader", 49 to "TextAsset", 74 to "AnimationClip", 83 to "AudioClip", 89 to "Cubemap",
            90 to "Avatar", 91 to "AnimatorController", 95 to "Animator", 114 to "MonoBehaviour",
            115 to "MonoScript", 128 to "Font", 142 to "AssetBundle", 152 to "MovieTexture", 156 to "TerrainData",
            212 to "SpriteRenderer", 213 to "Sprite", 222 to "CanvasRenderer", 223 to "Canvas", 224 to "RectTransform",
            329 to "VideoClip", 687078895 to "SpriteAtlas",
        )
    }
}
