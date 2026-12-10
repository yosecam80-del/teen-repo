package dev.bosz.localfm

import kotlin.math.abs

data class QrMatrix(
    val size: Int,
    val modules: Array<BooleanArray>
) {
    fun get(x: Int, y: Int): Boolean = modules[y][x]
}

/**
 * Bo sinh ma QR thuan Kotlin theo chuan ISO/IEC 18004 (Byte mode, ECC Level M, Version 1..10).
 * Khong keo bat ky thu vien ngoai nao; ho tro link den ~210 byte UTF-8.
 */
object QrCodeEncoder {

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val dataCodewords: Int,
        val eccPerBlock: Int,
        val g1Blocks: Int,
        val g1Data: Int,
        val g2Blocks: Int,
        val g2Data: Int,
        val alignCoords: IntArray
    )

    // Bang thong so chuan ISO/IEC 18004 cho ECC Level M (Version 1..10)
    private val SPECS_M = arrayOf(
        VersionSpec(1, 26, 16, 10, 1, 16, 0, 0, intArrayOf()),
        VersionSpec(2, 44, 28, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 70, 44, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 100, 64, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 134, 86, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 172, 108, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 196, 124, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 154, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 182, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 216, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50))
    )

    fun encode(text: String): QrMatrix {
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS_M.firstOrNull { sp ->
            val countBits = if (sp.version <= 9) 8 else 16
            val neededBits = 4 + countBits + payload.size * 8
            neededBits <= sp.dataCodewords * 8
        } ?: throw IllegalArgumentException("Chuỗi quá dài cho QR V1..V10 (${payload.size} byte)")

        val dataBytes = buildDataCodewords(payload, spec)
        val allCodewords = addEccAndInterleave(dataBytes, spec)

        val size = spec.version * 4 + 17
        val baseModules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        drawFunctionPatterns(spec, size, baseModules, isFunction)
        drawCodewords(allCodewords, size, baseModules, isFunction)

        // Danh gia ca 8 mask va chon mask co diem phat thap nhat (de quet nhat)
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseModules

        for (mask in 0..7) {
            val candidate = Array(size) { y -> baseModules[y].clone() }
            applyMask(mask, size, candidate, isFunction)
            drawFormatBits(mask, size, candidate)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestGrid = candidate
            }
        }
        drawFormatBits(bestMask, size, bestGrid)
        return QrMatrix(size, bestGrid)
    }

    private fun buildDataCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
        val capacityBits = spec.dataCodewords * 8
        val bits = ArrayList<Boolean>(capacityBits)

        fun appendBits(value: Int, bitCount: Int) {
            for (i in (bitCount - 1) downTo 0) {
                bits.add(((value ushr i) and 1) != 0)
            }
        }

        // Byte mode indicator = 0100
        appendBits(0b0100, 4)
        val countBits = if (spec.version <= 9) 8 else 16
        appendBits(payload.size, countBits)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        // Terminator (toi da 4 bit 0)
        val terminator = minOf(4, capacityBits - bits.size)
        repeat(terminator) { bits.add(false) }

        // Pad den boi so cua 8
        while (bits.size % 8 != 0) bits.add(false)

        val out = ByteArray(spec.dataCodewords)
        var byteIdx = 0
        var i = 0
        while (i < bits.size) {
            var v = 0
            for (b in 0..7) {
                v = (v shl 1) or (if (bits[i + b]) 1 else 0)
            }
            out[byteIdx++] = v.toByte()
            i += 8
        }

        // Pad xen ke 0xEC, 0x11
        var toggle = true
        while (byteIdx < out.size) {
            out[byteIdx++] = (if (toggle) 0xEC else 0x11).toByte()
            toggle = !toggle
        }
        return out
    }

    private fun addEccAndInterleave(data: ByteArray, spec: VersionSpec): ByteArray {
        val totalBlocks = spec.g1Blocks + spec.g2Blocks
        val dataBlocks = ArrayList<ByteArray>(totalBlocks)
        val eccBlocks = ArrayList<ByteArray>(totalBlocks)
        val div = rsComputeDivisor(spec.eccPerBlock)

        var offset = 0
        repeat(spec.g1Blocks) {
            val block = data.copyOfRange(offset, offset + spec.g1Data)
            offset += spec.g1Data
            dataBlocks.add(block)
            eccBlocks.add(rsComputeRemainder(block, div))
        }
        repeat(spec.g2Blocks) {
            val block = data.copyOfRange(offset, offset + spec.g2Data)
            offset += spec.g2Data
            dataBlocks.add(block)
            eccBlocks.add(rsComputeRemainder(block, div))
        }

        val out = ByteArray(spec.totalCodewords)
        var pos = 0
        val maxDataLen = maxOf(spec.g1Data, spec.g2Data)
        for (i in 0 until maxDataLen) {
            for (blk in dataBlocks) {
                if (i < blk.size) out[pos++] = blk[i]
            }
        }
        for (i in 0 until spec.eccPerBlock) {
            for (blk in eccBlocks) {
                out[pos++] = blk[i]
            }
        }
        return out
    }

    private fun rsMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun rsComputeDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {
                var v = rsMultiply(result[j].toInt() and 0xFF, root)
                if (j + 1 < degree) {
                    v = v xor (result[j + 1].toInt() and 0xFF)
                }
                result[j] = v.toByte()
            }
            root = rsMultiply(root, 0x02)
        }
        return result
    }

    private fun rsComputeRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val deg = divisor.size
        val result = ByteArray(deg)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor (result[0].toInt() and 0xFF)
            System.arraycopy(result, 1, result, 0, deg - 1)
            result[deg - 1] = 0
            for (i in 0 until deg) {
                result[i] = ((result[i].toInt() and 0xFF) xor rsMultiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    private fun drawFunctionPatterns(
        spec: VersionSpec,
        size: Int,
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>
    ) {
        fun setFn(x: Int, y: Int, dark: Boolean) {
            modules[y][x] = dark
            isFunction[y][x] = true
        }

        // Timing patterns
        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        // 3 Finder patterns + separators
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val xx = cx + dx
                    val yy = cy + dy
                    if (xx in 0 until size && yy in 0 until size) {
                        val dist = maxOf(abs(dx), abs(dy))
                        setFn(xx, yy, dist != 2 && dist != 4)
                    }
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // Alignment patterns
        val coords = spec.alignCoords
        for (i in coords.indices) {
            for (j in coords.indices) {
                val isCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == coords.lastIndex) ||
                    (i == coords.lastIndex && j == 0)
                if (!isCorner) {
                    val cx = coords[i]
                    val cy = coords[j]
                    for (dy in -2..2) {
                        for (dx in -2..2) {
                            setFn(cx + dx, cy + dy, maxOf(abs(dx), abs(dy)) != 1)
                        }
                    }
                }
            }
        }

        // Danh dau o Format Info + Dark module
        for (i in 0..5) setFn(8, i, false)
        setFn(8, 7, false)
        setFn(8, 8, false)
        setFn(7, 8, false)
        for (i in 9..14) setFn(14 - i, 8, false)
        for (i in 0..7) setFn(size - 1 - i, 8, false)
        for (i in 8..14) setFn(8, size - 15 + i, false)
        setFn(8, size - 8, true)

        // Version Info cho Version >= 7
        if (spec.version >= 7) {
            var rem = spec.version
            repeat(12) {
                rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            }
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val bit = ((bits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFn(a, b, bit)
                setFn(b, a, bit)
            }
        }
    }

    private fun drawCodewords(
        data: ByteArray,
        size: Int,
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>
    ) {
        var bitIdx = 0
        val totalBits = data.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            val upward = ((right + 1) and 2) == 0
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunction[y][x] && bitIdx < totalBits) {
                        val b = data[bitIdx ushr 3].toInt() and 0xFF
                        modules[y][x] = ((b ushr (7 - (bitIdx and 7))) and 1) != 0
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(
        mask: Int,
        size: Int,
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>
    ) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunction[y][x]) {
                    val invert = when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> (x / 3 + y / 2) % 2 == 0
                        5 -> (x * y) % 2 + (x * y) % 3 == 0
                        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    }
                    if (invert) modules[y][x] = !modules[y][x]
                }
            }
        }
    }

    private fun drawFormatBits(mask: Int, size: Int, modules: Array<BooleanArray>) {
        // ECC Level M format bits = 00
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0

        for (i in 0..5) modules[i][8] = bit(i)
        modules[7][8] = bit(6)
        modules[8][8] = bit(7)
        modules[8][7] = bit(8)
        for (i in 9..14) modules[8][14 - i] = bit(i)

        for (i in 0..7) modules[8][size - 1 - i] = bit(i)
        for (i in 8..14) modules[size - 15 + i][8] = bit(i)
        modules[size - 8][8] = true
    }

    private fun computePenalty(size: Int, m: Array<BooleanArray>): Int {
        var score = 0
        // Rule 1: 5+ cung mau lien tiep theo hang/cot
        for (y in 0 until size) {
            var runColor = m[y][0]
            var runLen = 1
            for (x in 1 until size) {
                if (m[y][x] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = m[y][x]
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = m[0][x]
            var runLen = 1
            for (y in 1 until size) {
                if (m[y][x] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = m[y][x]
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        // Rule 2: khoi 2x2 cung mau
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) {
                    score += 3
                }
            }
        }
        // Rule 4: can bang ty le den/trang
        var dark = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (m[y][x]) dark++
            }
        }
        val total = size * size
        val k = (abs(dark * 20 - total * 10) + total - 1) / total - 1
        if (k > 0) score += k * 10
        return score
    }
}
