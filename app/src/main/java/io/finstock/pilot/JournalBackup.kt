package io.finstock.pilot

import java.io.*
import java.security.SecureRandom
import java.time.LocalDate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Portable M00 journal only. The recovery key is kept out of the envelope. */
object JournalBackup {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_ROWS = 25_000
    private val header = "FinStock:pilot:1\n".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    fun recoveryCode(): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also { random.nextBytes(it) })

    private fun key(code: String): SecretKeySpec {
        require(code.length == 43)
        val raw = Base64.getUrlDecoder().decode(code)
        require(raw.size == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(raw) == code)
        return SecretKeySpec(raw, "AES")
    }

    private fun validate(rows: List<Entry>) {
        require(rows.size <= MAX_ROWS)
        val seen = hashSetOf<String>()
        var rub = 1000000L
        var usd = 0L
        for (r in rows) {
            require(r.id.length in 1..128 && seen.add(r.id))
            require(r.day.length == 10 && LocalDate.parse(r.day).toString() == r.day)
            require(r.category.length in 1..1024)
            require(r.rub in -99999999999999L..99999999999999L && r.usd in 0..99999999999999L)
            rub = Math.addExact(rub, r.rub)
            usd = Math.addExact(usd, r.usd)
        }
    }

    fun seal(rows: List<Entry>, code: String): ByteArray {
        validate(rows)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(rows.size)
            for (r in rows) {
                out.writeUTF(r.id)
                out.writeUTF(r.day)
                out.writeUTF(r.category)
                out.writeLong(r.rub)
                out.writeLong(r.usd)
                out.writeInt(r.kind)
                require(bytes.size() <= MAX_BYTES - header.size - 28)
            }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(code))
        check(cipher.iv.size == 12)
        cipher.updateAAD(header)
        return header + cipher.iv + cipher.doFinal(bytes.toByteArray())
    }

    fun readBounded(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n == -1) return out.toByteArray()
            require(n > 0 && out.size() + n <= MAX_BYTES)
            out.write(buffer, 0, n)
        }
    }

    fun open(bytes: ByteArray, code: String): List<Entry> {
        val start = header.size + 12
        require(bytes.size in (start + 20)..MAX_BYTES)
        require(header.contentEquals(bytes.copyOfRange(0, header.size)))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(code), GCMParameterSpec(128, bytes, header.size, 12))
        cipher.updateAAD(header)
        val plain = cipher.doFinal(bytes, start, bytes.size - start)
        return DataInputStream(plain.inputStream()).use { input ->
            val count = input.readInt()
            require(count in 0..MAX_ROWS)
            val rows = List(count) {
                Entry(input.readUTF(), input.readUTF(), input.readUTF(), input.readLong(), input.readLong(), input.readInt())
            }
            require(input.read() == -1)
            validate(rows)
            rows
        }
    }
}
