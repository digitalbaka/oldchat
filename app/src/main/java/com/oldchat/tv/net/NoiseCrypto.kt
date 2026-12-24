@file:OptIn(ExperimentalUnsignedTypes::class)

package com.oldchat.tv.net

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 主服 /v3 加密通道所需的最小密码学实现：
 * X25519（Curve25519 标量乘）、ChaCha20-Poly1305 AEAD、HKDF-SHA256。
 *
 * Android 5.1 上既没有 XDH KeyAgreement，也没有 ChaCha20-Poly1305 的 Cipher，
 * 所以这里用纯 Kotlin 实现，不依赖系统版本。
 */
internal object NoiseCrypto {

    private val BASE_POINT = ByteArray(32).also { it[0] = 9 }
    private val C_121665 = LongArray(16).also { it[0] = 56129L; it[1] = 1L }
    private val random = SecureRandom()

    private val MASK26 = 0x3FFFFFFuL
    private val MASK32 = 0xFFFFFFFFuL

    fun basePoint(): ByteArray = BASE_POINT.copyOf()

    fun random32(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    fun sha256(a: ByteArray?, b: ByteArray?): ByteArray {
        val na = a?.size ?: 0
        val nb = b?.size ?: 0
        val buf = ByteArray(na + nb)
        if (na > 0) System.arraycopy(a!!, 0, buf, 0, na)
        if (nb > 0) System.arraycopy(b!!, 0, buf, na, nb)
        return MessageDigest.getInstance("SHA-256").digest(buf)
    }

    fun hmacSha256(key: ByteArray, data: ByteArray?): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data ?: ByteArray(0))
    }

    /** HKDF-SHA256 取两段：返回 [first, second]，与主服的实现保持一致。 */
    fun hkdf2(ck: ByteArray, input: ByteArray): Array<ByteArray> {
        val prk = hmacSha256(ck, input)
        val first = hmacSha256(prk, byteArrayOf(1))
        val second = hmacSha256(prk, first + byteArrayOf(2))
        return arrayOf(first, second)
    }

    /** 12 字节 nonce：低 8 字节小端写在第 4~11 位（RFC 7539）。 */
    fun nonce(n: Long): ByteArray {
        val out = ByteArray(12)
        for (i in 0 until 8) out[i + 4] = ((n shr (i * 8)) and 0xFF).toByte()
        return out
    }

    // ---------------- ChaCha20-Poly1305 ----------------

    fun aeadSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        val block = ByteArray(64)
        chachaBlock(key, 0u, nonce, block)
        val polyKey = block.copyOfRange(0, 32)
        val ct = chachaXor(key, 1u, nonce, plaintext)
        val tag = poly1305(polyKey, macData(ad, ct))
        return ct + tag
    }

    fun aeadOpen(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        if (ciphertext.size < 16) throw IllegalArgumentException("密文太短")
        val bodyLen = ciphertext.size - 16
        val ct = ciphertext.copyOfRange(0, bodyLen)
        val block = ByteArray(64)
        chachaBlock(key, 0u, nonce, block)
        val polyKey = block.copyOfRange(0, 32)
        val tag = poly1305(polyKey, macData(ad, ct))
        var diff = 0
        for (i in 0 until 16) diff = diff or (tag[i].toInt() xor ciphertext[bodyLen + i].toInt())
        if (diff != 0) throw IllegalStateException("认证失败")
        return chachaXor(key, 1u, nonce, ct)
    }

    private fun macData(ad: ByteArray, ct: ByteArray): ByteArray {
        val adPad = (16 - ad.size % 16) % 16
        val ctPad = (16 - ct.size % 16) % 16
        val out = ByteArray(ad.size + adPad + ct.size + ctPad + 16)
        System.arraycopy(ad, 0, out, 0, ad.size)
        var pos = ad.size + adPad
        System.arraycopy(ct, 0, out, pos, ct.size)
        pos += ct.size + ctPad
        store32(out, pos, ad.size.toUInt())
        store32(out, pos + 4, 0u)
        store32(out, pos + 8, ct.size.toUInt())
        store32(out, pos + 12, 0u)
        return out
    }

    private fun quarter(x: UIntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = x[d] xor x[a]; x[d] = rotl(x[d], 16)
        x[c] += x[d]; x[b] = x[b] xor x[c]; x[b] = rotl(x[b], 12)
        x[a] += x[b]; x[d] = x[d] xor x[a]; x[d] = rotl(x[d], 8)
        x[c] += x[d]; x[b] = x[b] xor x[c]; x[b] = rotl(x[b], 7)
    }

    private fun rotl(v: UInt, n: Int): UInt = (v shl n) or (v shr (32 - n))

    private fun chachaBlock(key: ByteArray, counter: UInt, nonce: ByteArray, out: ByteArray) {
        val s = UIntArray(16)
        s[0] = 0x61707865u; s[1] = 0x3320646eu; s[2] = 0x79622d32u; s[3] = 0x6b206574u
        for (i in 0 until 8) s[4 + i] = load32(key, i * 4)
        s[12] = counter
        s[13] = load32(nonce, 0)
        s[14] = load32(nonce, 4)
        s[15] = load32(nonce, 8)
        val x = s.copyOf()
        for (i in 0 until 10) {
            quarter(x, 0, 4, 8, 12)
            quarter(x, 1, 5, 9, 13)
            quarter(x, 2, 6, 10, 14)
            quarter(x, 3, 7, 11, 15)
            quarter(x, 0, 5, 10, 15)
            quarter(x, 1, 6, 11, 12)
            quarter(x, 2, 7, 8, 13)
            quarter(x, 3, 4, 9, 14)
        }
        for (i in 0 until 16) store32(out, i * 4, x[i] + s[i])
    }

    private fun chachaXor(key: ByteArray, counter: UInt, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        val block = ByteArray(64)
        var pos = 0
        var c = counter
        while (pos < data.size) {
            chachaBlock(key, c, nonce, block)
            val n = minOf(64, data.size - pos)
            for (i in 0 until n) out[pos + i] = (data[pos + i].toInt() xor block[i].toInt()).toByte()
            pos += n
            c++
        }
        return out
    }

    private fun poly1305(key: ByteArray, msg: ByteArray): ByteArray {
        val r0 = load32(key, 0).toULong() and MASK26
        val r1 = (load32(key, 3) shr 2).toULong() and 0x3FFFF03uL
        val r2 = (load32(key, 6) shr 4).toULong() and 0x3FFC0FFuL
        val r3 = (load32(key, 9) shr 6).toULong() and 0x3F03FFFuL
        val r4 = (load32(key, 12) shr 8).toULong() and 0xFFFFFuL
        val s1 = r1 * 5uL
        val s2 = r2 * 5uL
        val s3 = r3 * 5uL
        val s4 = r4 * 5uL

        var h0 = 0uL
        var h1 = 0uL
        var h2 = 0uL
        var h3 = 0uL
        var h4 = 0uL
        val block = ByteArray(17)
        var i = 0
        while (i < msg.size) {
            block.fill(0)
            val n = minOf(16, msg.size - i)
            System.arraycopy(msg, i, block, 0, n)
            block[n] = 1
            h0 += (load32(block, 0).toULong() and MASK26)
            h1 += ((load32(block, 3) shr 2).toULong() and MASK26)
            h2 += ((load32(block, 6) shr 4).toULong() and MASK26)
            h3 += ((load32(block, 9) shr 6).toULong() and MASK26)
            h4 += ((load32(block, 12) shr 8).toULong() or ((block[16].toInt() and 0xFF).toULong() shl 24))

            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            val d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            val d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            val d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            val d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0
            var carry = d0 shr 26
            h0 = d0 and MASK26
            val e1 = d1 + carry
            carry = e1 shr 26
            h1 = e1 and MASK26
            val e2 = d2 + carry
            carry = e2 shr 26
            h2 = e2 and MASK26
            val e3 = d3 + carry
            carry = e3 shr 26
            h3 = e3 and MASK26
            val e4 = d4 + carry
            carry = e4 shr 26
            h4 = e4 and MASK26
            h0 += carry * 5uL
            carry = h0 shr 26
            h0 = h0 and MASK26
            h1 += carry
            i += 16
        }

        var c = h1 shr 26; h1 = h1 and MASK26
        h2 += c; c = h2 shr 26; h2 = h2 and MASK26
        h3 += c; c = h3 shr 26; h3 = h3 and MASK26
        h4 += c; c = h4 shr 26; h4 = h4 and MASK26
        h0 += c * 5uL; c = h0 shr 26; h0 = h0 and MASK26; h1 += c

        // g = h + 5，如果 g >= p 就取 g，否则保留 h
        var g0 = h0 + 5uL
        c = g0 shr 26; g0 = g0 and MASK26
        var g1 = h1 + c; c = g1 shr 26; g1 = g1 and MASK26
        var g2 = h2 + c; c = g2 shr 26; g2 = g2 and MASK26
        var g3 = h3 + c; c = g3 shr 26; g3 = g3 and MASK26
        val g4 = h4 + c - (1uL shl 26)
        val mask = (g4 shr 63) - 1uL
        h0 = (h0 and mask.inv()) or (g0 and mask)
        h1 = (h1 and mask.inv()) or (g1 and mask)
        h2 = (h2 and mask.inv()) or (g2 and mask)
        h3 = (h3 and mask.inv()) or (g3 and mask)
        h4 = (h4 and mask.inv()) or (g4 and mask)

        val f0 = (h0 or (h1 shl 26)) and MASK32
        val f1 = ((h1 shr 6) or (h2 shl 20)) and MASK32
        val f2 = ((h2 shr 12) or (h3 shl 14)) and MASK32
        val f3 = ((h3 shr 18) or (h4 shl 8)) and MASK32

        val a0 = f0 + load32(key, 16).toULong()
        val a1 = f1 + load32(key, 20).toULong() + (a0 shr 32)
        val a2 = f2 + load32(key, 24).toULong() + (a1 shr 32)
        val a3 = f3 + load32(key, 28).toULong() + (a2 shr 32)
        val out = ByteArray(16)
        store32(out, 0, a0.toUInt())
        store32(out, 4, a1.toUInt())
        store32(out, 8, a2.toUInt())
        store32(out, 12, a3.toUInt())
        return out
    }

    // ---------------- X25519 ----------------

    fun scalarMult(n: ByteArray, p: ByteArray): ByteArray {
        val z = n.copyOf(32)
        z[31] = (((n[31].toInt() and 0x7F) or 0x40)).toByte()
        z[0] = (z[0].toInt() and 0xF8).toByte()

        val t = LongArray(80)
        unpack(t, p)
        val x = LongArray(16)
        val a = LongArray(16)
        val b = LongArray(16)
        val c = LongArray(16)
        val d = LongArray(16)
        val e = LongArray(16)
        for (i in 0 until 16) {
            a[i] = t[i]
            x[i] = 0
            b[i] = 0
            c[i] = 0
        }
        x[0] = 1
        c[0] = 1

        for (i in 254 downTo 0) {
            val bit = (z[i shr 3].toInt() ushr (i and 7)) and 1
            sel(x, a, bit)
            sel(b, c, bit)
            add(d, x, b)
            sub(x, x, b)
            add(b, a, c)
            sub(a, a, c)
            sqr(c, d)
            sqr(e, x)
            mul(x, b, x)
            mul(b, a, d)
            add(d, x, b)
            sub(x, x, b)
            sqr(a, x)
            sub(b, c, e)
            mul(x, b, C_121665)
            add(x, x, c)
            mul(b, b, x)
            mul(x, c, e)
            mul(c, a, t)
            sqr(a, d)
            sel(x, a, bit)
            sel(b, c, bit)
        }

        for (i in 0 until 16) {
            t[i + 16] = x[i]
            t[i + 32] = b[i]
            t[i + 48] = a[i]
            t[i + 64] = c[i]
        }
        val invOut = LongArray(16)
        System.arraycopy(t, 32, invOut, 0, 16)
        inv(invOut, invOut)
        val res = LongArray(16)
        System.arraycopy(t, 16, res, 0, 16)
        mul(res, res, invOut)
        val out = ByteArray(32)
        pack(out, res)
        return out
    }

    private fun car(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 65536L
            val c = o[i] shr 16
            if (i < 15) {
                o[i + 1] += c - 1
            } else {
                o[0] += 38 * (c - 1)
            }
            o[i] -= c shl 16
        }
    }

    private fun sel(p: LongArray, q: LongArray, b: Int) {
        val mask = if (b != 0) -1L else 0L
        for (i in 0 until 16) {
            val t = mask and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun pack(o: ByteArray, n: LongArray) {
        val m = n.copyOf(16)
        val tmp = LongArray(16)
        car(m); car(m); car(m)
        for (round in 0 until 2) {
            tmp[0] = m[0] - 65517L
            for (j in 1 until 15) {
                tmp[j] = m[j] - 65535L - ((tmp[j - 1] shr 16) and 1)
                tmp[j - 1] = tmp[j - 1] and 0xFFFFL
            }
            tmp[15] = m[15] - 32767L - ((tmp[14] shr 16) and 1)
            val borrow = ((tmp[15] shr 16) and 1).toInt()
            tmp[14] = tmp[14] and 0xFFFFL
            sel(m, tmp, 1 - borrow)
        }
        for (k in 0 until 16) {
            o[2 * k] = (m[k] and 0xFFL).toByte()
            o[2 * k + 1] = ((m[k] shr 8) and 0xFFL).toByte()
        }
    }

    private fun unpack(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) {
            o[i] = (n[2 * i].toLong() and 0xFF) or ((n[2 * i + 1].toLong() and 0xFF) shl 8)
        }
        o[15] = o[15] and 32767L
    }

    private fun add(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] + b[i]
    }

    private fun sub(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] - b[i]
    }

    private fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (j in 0 until 16) {
            for (k in 0 until 16) {
                t[j + k] += a[j] * b[k]
            }
        }
        for (l in 0 until 15) t[l] += 38 * t[l + 16]
        for (m in 0 until 16) o[m] = t[m]
        car(o)
        car(o)
    }

    private fun sqr(o: LongArray, a: LongArray) = mul(o, a, a)

    private fun inv(o: LongArray, i: LongArray) {
        val c = i.copyOf(16)
        for (n in 253 downTo 0) {
            sqr(c, c)
            if (n != 2 && n != 4) mul(c, c, i)
        }
        System.arraycopy(c, 0, o, 0, 16)
    }

    // ---------------- 字节工具 ----------------

    fun load32(b: ByteArray, i: Int): UInt =
        (b[i].toInt() and 0xFF).toUInt() or
            ((b[i + 1].toInt() and 0xFF).toUInt() shl 8) or
            ((b[i + 2].toInt() and 0xFF).toUInt() shl 16) or
            ((b[i + 3].toInt() and 0xFF).toUInt() shl 24)

    private fun store32(b: ByteArray, i: Int, v: UInt) {
        b[i] = (v and 0xFFu).toByte()
        b[i + 1] = ((v shr 8) and 0xFFu).toByte()
        b[i + 2] = ((v shr 16) and 0xFFu).toByte()
        b[i + 3] = ((v shr 24) and 0xFFu).toByte()
    }

    fun hexToBytes(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = ((s[i * 2].digitToInt(16) shl 4) or s[i * 2 + 1].digitToInt(16)).toByte()
        }
        return out
    }

    fun bytesToHex(b: ByteArray?): String {
        if (b == null) return ""
        val sb = StringBuilder(b.size * 2)
        for (v in b) sb.append("%02x".format(v.toInt() and 0xFF))
        return sb.toString()
    }
}
