package com.cameratrack.core.export

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal, specification-conformant FBX binary (version 7400) node tree writer and reader.
 *
 * Layout (FBX 7.4 binary): 23-byte magic, u32 version, node records, footer.
 * Node record: u32 endOffset, u32 numProperties, u32 propertyListLen, u8 nameLen, name,
 * properties, nested records, 13-byte null record if the node has children (or has no
 * properties). Arrays are written uncompressed (encoding 0), which every reader supports.
 * The header/footer constants follow those written by Blender's own FBX exporter
 * (io_scene_fbx/encode_bin.py) so files are accepted by Blender, Autodesk FBX SDK based
 * importers (Unreal, Unity, Maya) and others.
 */
class FbxNode(val name: String) {
    val props = ArrayList<Any>()
    val children = ArrayList<FbxNode>()

    fun prop(v: Any): FbxNode { props.add(v); return this }
    fun child(name: String, vararg values: Any): FbxNode {
        val n = FbxNode(name)
        values.forEach { n.props.add(it) }
        children.add(n)
        return n
    }
    fun add(n: FbxNode): FbxNode { children.add(n); return n }

    fun find(name: String): FbxNode? = children.firstOrNull { it.name == name }
    fun findAll(name: String): List<FbxNode> = children.filter { it.name == name }

    override fun toString() = "$name${props.map { if (it is LongArray) "l[${it.size}]" else if (it is FloatArray) "f[${it.size}]" else it.toString() }}"
}

/** Raw bytes property (type 'R'). */
class FbxRaw(val bytes: ByteArray)

object FbxBinary {
    const val VERSION = 7400
    private val HEAD_MAGIC = "Kaydara FBX Binary  ".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x1a, 0x00)
    val FILE_ID = byteArrayOf(0x28, 0xb3.toByte(), 0x2a, 0xeb.toByte(), 0xb6.toByte(), 0x24, 0xcc.toByte(), 0xc2.toByte(),
        0xbf.toByte(), 0xc8.toByte(), 0xb0.toByte(), 0x2a, 0xa9.toByte(), 0x2b, 0xfc.toByte(), 0xf1.toByte())
    const val TIME_ID = "1970-01-01 10:00:00:000"
    private val FOOT_ID = byteArrayOf(0xfa.toByte(), 0xbc.toByte(), 0xab.toByte(), 0x09, 0xd0.toByte(), 0xc8.toByte(), 0xd4.toByte(),
        0x66, 0xb1.toByte(), 0x76, 0xfb.toByte(), 0x83.toByte(), 0x1c, 0xf7.toByte(), 0x26, 0x7e)
    private val FOOT_MAGIC = byteArrayOf(0xf8.toByte(), 0x5a, 0x8c.toByte(), 0x6a, 0xde.toByte(), 0xf5.toByte(), 0xd9.toByte(), 0x7e,
        0xec.toByte(), 0xe9.toByte(), 0x0c, 0xe3.toByte(), 0x75, 0x8f.toByte(), 0x29, 0x0b)
    private const val SENTINEL = 13

    /** FBX time unit: 46186158000 ticks per second. */
    const val KTIME_PER_SECOND = 46186158000L

    fun secondsToKTime(s: Double): Long = Math.round(s * KTIME_PER_SECOND.toDouble())

    // ---------------------------------------------------------------- writing

    private fun encodeProp(v: Any, out: ByteArrayOutputStream) {
        fun le(size: Int, f: (ByteBuffer) -> Unit) {
            val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); f(b); out.write(b.array())
        }
        when (v) {
            is Boolean -> { out.write('C'.code); out.write(if (v) 1 else 0) }
            is Short -> { out.write('Y'.code); le(2) { it.putShort(v) } }
            is Int -> { out.write('I'.code); le(4) { it.putInt(v) } }
            is Float -> { out.write('F'.code); le(4) { it.putFloat(v) } }
            is Double -> { out.write('D'.code); le(8) { it.putDouble(v) } }
            is Long -> { out.write('L'.code); le(8) { it.putLong(v) } }
            is String -> {
                val bytes = v.toByteArray(Charsets.UTF_8)
                out.write('S'.code); le(4) { it.putInt(bytes.size) }; out.write(bytes)
            }
            is FbxName -> {
                // "Name\0\1Class" as used for object names.
                val bytes = v.encoded()
                out.write('S'.code); le(4) { it.putInt(bytes.size) }; out.write(bytes)
            }
            is FbxRaw -> { out.write('R'.code); le(4) { it.putInt(v.bytes.size) }; out.write(v.bytes) }
            is FloatArray -> { out.write('f'.code); le(12) { it.putInt(v.size); it.putInt(0); it.putInt(v.size * 4) }; le(v.size * 4) { b -> v.forEach { b.putFloat(it) } } }
            is DoubleArray -> { out.write('d'.code); le(12) { it.putInt(v.size); it.putInt(0); it.putInt(v.size * 8) }; le(v.size * 8) { b -> v.forEach { b.putDouble(it) } } }
            is LongArray -> { out.write('l'.code); le(12) { it.putInt(v.size); it.putInt(0); it.putInt(v.size * 8) }; le(v.size * 8) { b -> v.forEach { b.putLong(it) } } }
            is IntArray -> { out.write('i'.code); le(12) { it.putInt(v.size); it.putInt(0); it.putInt(v.size * 4) }; le(v.size * 4) { b -> v.forEach { b.putInt(it) } } }
            else -> throw IllegalArgumentException("Unsupported FBX property type ${v::class}")
        }
    }

    private fun writeNode(n: FbxNode, out: ByteArrayOutputStream, startOffset: Long, isLast: Boolean): Long {
        val propBytes = ByteArrayOutputStream()
        n.props.forEach { encodeProp(it, propBytes) }
        val nameBytes = n.name.toByteArray(Charsets.US_ASCII)
        require(nameBytes.size < 256)
        // children
        val childBytes = ByteArrayOutputStream()
        var childOffset = startOffset + 13 + nameBytes.size + propBytes.size()
        if (n.children.isNotEmpty()) {
            n.children.forEachIndexed { i, c ->
                childOffset = writeNode(c, childBytes, childOffset, i == n.children.size - 1)
            }
            childBytes.write(ByteArray(SENTINEL)); childOffset += SENTINEL
        } else if ((n.props.isEmpty() && !isLast) || n.name == "AnimationStack" || n.name == "AnimationLayer") {
            childBytes.write(ByteArray(SENTINEL)); childOffset += SENTINEL
        }
        val end = childOffset
        val hdr = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(end.toInt()); hdr.putInt(n.props.size); hdr.putInt(propBytes.size()); hdr.put(nameBytes.size.toByte())
        out.write(hdr.array(), 0, 13)
        out.write(nameBytes)
        propBytes.writeTo(out)
        childBytes.writeTo(out)
        return end
    }

    fun write(rootChildren: List<FbxNode>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(HEAD_MAGIC)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(VERSION).array())
        var offset = out.size().toLong()
        val body = ByteArrayOutputStream()
        rootChildren.forEach { offset = writeNode(it, body, offset, false) }
        body.write(ByteArray(SENTINEL)); offset += SENTINEL
        require(offset < Int.MAX_VALUE) { "FBX 7.4 files are limited to 2 GiB" }
        body.writeTo(out)
        out.write(FOOT_ID)
        out.write(ByteArray(4))
        val ofs = out.size()
        var pad = ((ofs + 15) and 15.inv()) - ofs
        if (pad == 0) pad = 16
        out.write(ByteArray(pad))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(VERSION).array())
        out.write(ByteArray(120))
        out.write(FOOT_MAGIC)
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- reading (self-validation)

    fun read(bytes: ByteArray): List<FbxNode> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(HEAD_MAGIC.size)
        b.get(magic)
        if (!magic.contentEquals(HEAD_MAGIC)) throw IOException("Not a binary FBX file")
        val version = b.int
        if (version >= 7500) throw IOException("FBX $version not supported by this reader")
        val nodes = ArrayList<FbxNode>()
        while (true) {
            val n = readNode(b) ?: break
            nodes.add(n)
        }
        return nodes
    }

    private fun readNode(b: ByteBuffer): FbxNode? {
        val end = b.int
        val numProps = b.int
        b.int // prop list length
        val nameLen = b.get().toInt() and 0xFF
        if (end == 0) return null
        val nameB = ByteArray(nameLen); b.get(nameB)
        val node = FbxNode(String(nameB, Charsets.US_ASCII))
        repeat(numProps) { node.props.add(readProp(b)) }
        while (b.position() < end) {
            val c = readNode(b) ?: break
            node.children.add(c)
        }
        if (b.position() != end) throw IOException("FBX node '${node.name}' size mismatch")
        return node
    }

    private fun readProp(b: ByteBuffer): Any {
        return when (val t = b.get().toInt().toChar()) {
            'C' -> b.get().toInt() != 0
            'Y' -> b.short
            'I' -> b.int
            'F' -> b.float
            'D' -> b.double
            'L' -> b.long
            'S', 'R' -> {
                val len = b.int; val a = ByteArray(len); b.get(a)
                if (t == 'S') String(a, Charsets.UTF_8) else FbxRaw(a)
            }
            'f', 'd', 'l', 'i', 'b' -> {
                val n = b.int; val enc = b.int; val clen = b.int
                if (enc != 0) {
                    val raw = ByteArray(clen); b.get(raw)
                    val inf = java.util.zip.Inflater(); inf.setInput(raw)
                    val elem = when (t) { 'f', 'i' -> 4; 'd', 'l' -> 8; else -> 1 }
                    val outArr = ByteArray(n * elem); inf.inflate(outArr); inf.end()
                    decodeArray(t, ByteBuffer.wrap(outArr).order(ByteOrder.LITTLE_ENDIAN), n)
                } else decodeArray(t, b, n)
            }
            else -> throw IOException("Unknown FBX property type '$t'")
        }
    }

    private fun decodeArray(t: Char, b: ByteBuffer, n: Int): Any = when (t) {
        'f' -> FloatArray(n) { b.float }
        'd' -> DoubleArray(n) { b.double }
        'l' -> LongArray(n) { b.long }
        'i' -> IntArray(n) { b.int }
        else -> BooleanArray(n) { b.get().toInt() != 0 }
    }
}

/** FBX object name "Name::Class" encoded as Name\u0000\u0001Class in binary files. */
data class FbxName(val name: String, val cls: String) {
    fun encoded(): ByteArray = name.toByteArray(Charsets.UTF_8) + byteArrayOf(0, 1) + cls.toByteArray(Charsets.UTF_8)
}
