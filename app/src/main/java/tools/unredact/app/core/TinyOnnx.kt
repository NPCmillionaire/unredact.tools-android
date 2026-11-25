package tools.unredact.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * A minimal ONNX interpreter: just enough of opset 11 to run YuNet on the CPU in pure Kotlin.
 * It replaces ONNX Runtime, which was ~14 MB of native code per ABI for a 53k-parameter model.
 *
 * Supported: Conv (any group, square kernel, symmetric pads, no dilation), Relu, Sigmoid, Add,
 * MaxPool (no padding), Resize (nearest, integer scale), Transpose, Reshape. Batch size 1, float32.
 * Anything else throws at load time, so a model swap can't silently run wrong.
 */
class TinyOnnx(model: ByteArray) {
    class Tensor(val shape: IntArray, val data: FloatArray)

    private class Node(val op: String, val inputs: List<String>, val outputs: List<String>, val attrs: Map<String, Any>)

    private val nodes = mutableListOf<Node>()
    private val weights = mutableMapOf<String, Tensor>()
    private val longs = mutableMapOf<String, LongArray>()
    private var inputName = ""

    init {
        val graph = Pb(model).fields().firstOrNull { it.first == 7 }?.second as? ByteArray
            ?: throw IllegalArgumentException("not an ONNX model")
        val inits = mutableSetOf<String>()
        val graphInputs = mutableListOf<String>()
        for ((f, v) in Pb(graph).fields()) when (f) {
            1 -> nodes += parseNode(v as ByteArray)
            5 -> inits += parseTensor(v as ByteArray)
            11 -> graphInputs += Pb(v as ByteArray).string(1)
        }
        inputName = graphInputs.first { it !in inits }
        val supported = setOf("Conv", "Relu", "Sigmoid", "Add", "MaxPool", "Resize", "Transpose", "Reshape")
        nodes.firstOrNull { it.op !in supported }?.let { throw IllegalArgumentException("unsupported op ${it.op}") }
    }

    /** Runs the graph on [input] (NCHW) and returns the requested outputs. */
    fun run(input: Tensor, outputs: Collection<String>): Map<String, Tensor> {
        val env = HashMap<String, Tensor>(weights)
        env[inputName] = input
        // Free intermediates once their last consumer has run.
        val lastUse = HashMap<String, Int>()
        nodes.forEachIndexed { i, n -> n.inputs.forEach { lastUse[it] = i } }
        nodes.forEachIndexed { i, n ->
            val x = n.inputs.map { env[it] }
            env[n.outputs[0]] = when (n.op) {
                "Conv" -> conv(x[0]!!, x[1]!!, x.getOrNull(2), n.attrs)
                "Relu" -> map(x[0]!!) { max(it, 0f) }
                "Sigmoid" -> map(x[0]!!) { 1f / (1f + exp(-it)) }
                "Add" -> add(x[0]!!, x[1]!!)
                "MaxPool" -> maxPool(x[0]!!, n.attrs)
                "Resize" -> resize(x[0]!!, x.getOrNull(2) ?: x.last()!!)
                "Transpose" -> transpose(x[0]!!, n.attrs.ints("perm"))
                "Reshape" -> reshape(x[0]!!, longs[n.inputs[1]] ?: error("dynamic reshape"))
                else -> error(n.op)
            }
            for (name in n.inputs) if (lastUse[name] == i && name !in weights && name !in outputs) env.remove(name)
        }
        return outputs.associateWith { env[it] ?: throw IllegalArgumentException("no output $it") }
    }

    // ---- ops ----

    private fun conv(x: Tensor, w: Tensor, b: Tensor?, a: Map<String, Any>): Tensor {
        val (cin, h, wd) = Triple(x.shape[1], x.shape[2], x.shape[3])
        val cout = w.shape[0]; val k = w.shape[2]
        require(w.shape[3] == k) { "non-square kernel" }
        require(a.ints("dilations", intArrayOf(1, 1)).all { it == 1 }) { "dilated conv" }
        val group = (a["group"] as? Long)?.toInt() ?: 1
        val s = a.ints("strides", intArrayOf(1, 1)).also { require(it[0] == it[1]) }[0]
        val p = a.ints("pads", IntArray(4)).also { require(it.all { v -> v == it[0] }) }[0]
        val oh = (h + 2 * p - k) / s + 1; val ow = (wd + 2 * p - k) / s + 1
        val out = FloatArray(cout * oh * ow)
        val cinG = cin / group; val coutG = cout / group
        require(w.shape[1] == cinG) { "conv weight/input mismatch" }
        val plane = oh * ow
        if (b != null) for (co in 0 until cout) out.fill(b.data[co], co * plane, (co + 1) * plane)

        if (k == 1 && s == 1 && p == 0 && group == 1) { // pointwise: out[co] += w[co,ci] * in[ci]
            // Four output channels per pass so each input value is loaded once for four multiply-adds.
            var co = 0
            val xd = x.data; val wd4 = w.data
            while (co + 4 <= cout) {
                val o0 = co * plane; val o1 = o0 + plane; val o2 = o1 + plane; val o3 = o2 + plane
                for (ci in 0 until cin) {
                    val w0 = wd4[co * cin + ci]; val w1 = wd4[(co + 1) * cin + ci]
                    val w2 = wd4[(co + 2) * cin + ci]; val w3 = wd4[(co + 3) * cin + ci]
                    val ib = ci * plane
                    for (i in 0 until plane) {
                        val v = xd[ib + i]
                        out[o0 + i] += w0 * v; out[o1 + i] += w1 * v; out[o2 + i] += w2 * v; out[o3 + i] += w3 * v
                    }
                }
                co += 4
            }
            while (co < cout) {
                val o = co * plane
                for (ci in 0 until cin) {
                    val wv = wd4[co * cin + ci]
                    val ib = ci * plane
                    for (i in 0 until plane) out[o + i] += wv * xd[ib + i]
                }
                co++
            }
            return Tensor(intArrayOf(1, cout, oh, ow), out)
        }
        // General direct convolution, iterating kernel taps outermost so the inner loop is a row sweep.
        for (co in 0 until cout) {
            val g = co / coutG
            val o = co * plane
            for (cig in 0 until cinG) {
                val ci = g * cinG + cig
                val ib = ci * h * wd
                for (ky in 0 until k) for (kx in 0 until k) {
                    val wv = w.data[((co * cinG + cig) * k + ky) * k + kx]
                    if (wv == 0f) continue
                    // output columns whose input column (ox*s + kx - p) is in range
                    val ox0 = max(0, ceilDiv(p - kx, s)); val ox1 = min(ow, ceilDiv(wd + p - kx, s))
                    for (oy in 0 until oh) {
                        val iy = oy * s + ky - p
                        if (iy < 0 || iy >= h) continue
                        val row = ib + iy * wd + kx - p
                        val orow = o + oy * ow
                        var ox = ox0
                        while (ox < ox1) { out[orow + ox] += wv * x.data[row + ox * s]; ox++ }
                    }
                }
            }
        }
        return Tensor(intArrayOf(1, cout, oh, ow), out)
    }

    private fun maxPool(x: Tensor, a: Map<String, Any>): Tensor {
        val k = a.ints("kernel_shape")[0]; val s = a.ints("strides", intArrayOf(1, 1))[0]
        require(a.ints("pads", IntArray(4)).all { it == 0 } && (a["ceil_mode"] as? Long ?: 0L) == 0L) { "padded maxpool" }
        val (c, h, w) = Triple(x.shape[1], x.shape[2], x.shape[3])
        val oh = (h - k) / s + 1; val ow = (w - k) / s + 1
        val out = FloatArray(c * oh * ow)
        for (ch in 0 until c) for (oy in 0 until oh) for (ox in 0 until ow) {
            var m = Float.NEGATIVE_INFINITY
            for (ky in 0 until k) for (kx in 0 until k) m = max(m, x.data[(ch * h + oy * s + ky) * w + ox * s + kx])
            out[(ch * oh + oy) * ow + ox] = m
        }
        return Tensor(intArrayOf(1, c, oh, ow), out)
    }

    /** Nearest, asymmetric, floor: out[y][x] = in[y / sy][x / sx] for integer scales. */
    private fun resize(x: Tensor, scales: Tensor): Tensor {
        val sy = scales.data[2].toInt(); val sx = scales.data[3].toInt()
        require(scales.data[0] == 1f && scales.data[1] == 1f && sy.toFloat() == scales.data[2] && sx.toFloat() == scales.data[3]) { "non-integer resize" }
        val (c, h, w) = Triple(x.shape[1], x.shape[2], x.shape[3])
        val oh = h * sy; val ow = w * sx
        val out = FloatArray(c * oh * ow)
        for (ch in 0 until c) for (oy in 0 until oh) for (ox in 0 until ow)
            out[(ch * oh + oy) * ow + ox] = x.data[(ch * h + oy / sy) * w + ox / sx]
        return Tensor(intArrayOf(1, c, oh, ow), out)
    }

    private fun add(a: Tensor, b: Tensor): Tensor {
        require(a.shape.contentEquals(b.shape)) { "broadcast add" }
        return Tensor(a.shape, FloatArray(a.data.size) { a.data[it] + b.data[it] })
    }

    private fun transpose(x: Tensor, perm: IntArray): Tensor {
        require(perm.contentEquals(intArrayOf(0, 2, 3, 1))) { "transpose ${perm.toList()}" }
        val (c, h, w) = Triple(x.shape[1], x.shape[2], x.shape[3])
        val out = FloatArray(x.data.size)
        for (ch in 0 until c) for (i in 0 until h * w) out[i * c + ch] = x.data[ch * h * w + i]
        return Tensor(intArrayOf(1, h, w, c), out)
    }

    private fun reshape(x: Tensor, spec: LongArray): Tensor {
        val dims = IntArray(spec.size) { i -> if (spec[i] == 0L) x.shape[i] else spec[i].toInt() }
        val known = dims.filter { it > 0 }.fold(1, Int::times)
        dims.indexOfFirst { it < 0 }.takeIf { it >= 0 }?.let { dims[it] = x.data.size / known }
        return Tensor(dims, x.data)
    }

    private inline fun map(x: Tensor, f: (Float) -> Float) = Tensor(x.shape, FloatArray(x.data.size) { f(x.data[it]) })
    private fun ceilDiv(a: Int, b: Int) = Math.floorDiv(a + b - 1, b)

    // ---- protobuf ----

    private fun parseNode(b: ByteArray): Node {
        val ins = mutableListOf<String>(); val outs = mutableListOf<String>(); var op = ""
        val attrs = mutableMapOf<String, Any>()
        for ((f, v) in Pb(b).fields()) when (f) {
            1 -> ins += String(v as ByteArray)
            2 -> outs += String(v as ByteArray)
            4 -> op = String(v as ByteArray)
            5 -> {
                val ap = Pb(v as ByteArray)
                var name = ""; var i: Long? = null; val ints = mutableListOf<Long>(); var s: ByteArray? = null; var fl: Float? = null
                for ((af, av) in ap.fields()) when (af) {
                    1 -> name = String(av as ByteArray)
                    2 -> fl = Float.fromBits((av as Long).toInt())
                    3 -> i = av as Long
                    4 -> s = av as ByteArray
                    8 -> if (av is Long) ints += av else ints += Pb(av as ByteArray).packedVarints()
                }
                attrs[name] = when {
                    ints.isNotEmpty() -> ints.toLongArray()
                    i != null -> i
                    s != null -> String(s)
                    fl != null -> fl
                    else -> Unit
                }
            }
        }
        return Node(op, ins, outs, attrs)
    }

    /** Stores a TensorProto initializer; returns its name. */
    private fun parseTensor(b: ByteArray): String {
        val dims = mutableListOf<Long>(); var type = 0L; var name = ""; var raw = ByteArray(0)
        val floats = mutableListOf<Float>(); val ints64 = mutableListOf<Long>()
        for ((f, v) in Pb(b).fields()) when (f) {
            1 -> if (v is Long) dims += v else dims += Pb(v as ByteArray).packedVarints()
            2 -> type = v as Long
            4 -> if (v is ByteArray) ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { fb -> repeat(fb.remaining()) { floats += fb.get() } }
                 else floats += Float.fromBits((v as Long).toInt())
            7 -> if (v is Long) ints64 += v else ints64 += Pb(v as ByteArray).packedVarints()
            8 -> name = String(v as ByteArray)
            9 -> raw = v as ByteArray
        }
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        when (type) {
            1L -> {
                val data = if (raw.isNotEmpty()) FloatArray(raw.size / 4).also { bb.asFloatBuffer().get(it) } else floats.toFloatArray()
                weights[name] = Tensor(dims.map { it.toInt() }.toIntArray(), data)
            }
            7L -> longs[name] = if (raw.isNotEmpty()) LongArray(raw.size / 8).also { bb.asLongBuffer().get(it) } else ints64.toLongArray()
            else -> throw IllegalArgumentException("tensor type $type")
        }
        return name
    }

    /** Protobuf wire-format reader: varint (0), fixed64 (1), length-delimited (2), fixed32 (5). */
    private class Pb(val b: ByteArray) {
        var pos = 0
        fun varint(): Long {
            var r = 0L; var shift = 0
            while (true) {
                val c = b[pos++].toInt() and 0xFF
                r = r or ((c and 0x7F).toLong() shl shift)
                if (c < 0x80) return r
                shift += 7
            }
        }

        fun fields(): List<Pair<Int, Any>> {
            val out = mutableListOf<Pair<Int, Any>>()
            pos = 0
            while (pos < b.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                out += field to when ((key and 7).toInt()) {
                    0 -> varint()
                    1 -> ByteBuffer.wrap(b, pos, 8).order(ByteOrder.LITTLE_ENDIAN).long.also { pos += 8 }
                    2 -> { val n = varint().toInt(); b.copyOfRange(pos, pos + n).also { pos += n } }
                    5 -> (ByteBuffer.wrap(b, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL).also { pos += 4 }
                    else -> throw IllegalArgumentException("bad protobuf wire type")
                }
            }
            return out
        }

        fun string(field: Int) = fields().firstOrNull { it.first == field }?.let { String(it.second as ByteArray) } ?: ""
        fun packedVarints(): List<Long> { pos = 0; val r = mutableListOf<Long>(); while (pos < b.size) r += varint(); return r }
    }
}

private fun Map<String, Any>.ints(name: String, default: IntArray? = null): IntArray =
    (this[name] as? LongArray)?.map { it.toInt() }?.toIntArray() ?: default ?: throw IllegalArgumentException("missing attr $name")
