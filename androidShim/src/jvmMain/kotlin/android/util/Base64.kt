package android.util

/**
 * Desktop stand-in for `android.util.Base64`, matching Android's flag semantics:
 * DEFAULT wraps output at 76 chars with '\n' (and a trailing '\n'); NO_WRAP doesn't;
 * NO_PADDING drops '='; URL_SAFE uses '-' and '_'; CRLF wraps with "\r\n".
 * Decoding ignores whitespace and missing padding, as Android's decoder does.
 */
object Base64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val CRLF = 4
    const val URL_SAFE = 8
    const val NO_CLOSE = 16

    private const val LINE = 76

    @JvmStatic
    fun decode(str: String, flags: Int): ByteArray = decode(str.toByteArray(Charsets.US_ASCII), flags)

    @JvmStatic
    fun decode(input: ByteArray, flags: Int): ByteArray = decode(input, 0, input.size, flags)

    @JvmStatic
    fun decode(input: ByteArray, offset: Int, len: Int, flags: Int): ByteArray {
        val cleaned = StringBuilder(len)
        for (i in offset until offset + len) {
            val c = input[i].toInt().toChar()
            if (!c.isWhitespace()) cleaned.append(c)
        }
        // Lenient: accept both the standard and URL-safe alphabets whatever the flags say.
        val s = cleaned.toString().trimEnd('=').replace('-', '+').replace('_', '/')
        val pad = (4 - s.length % 4) % 4
        if (pad == 3) throw IllegalArgumentException("bad base-64")
        return java.util.Base64.getDecoder().decode(s + "=".repeat(pad))
    }

    @JvmStatic
    fun encodeToString(input: ByteArray, flags: Int): String = String(encode(input, flags), Charsets.US_ASCII)

    @JvmStatic
    fun encodeToString(input: ByteArray, offset: Int, len: Int, flags: Int): String =
        String(encode(input, offset, len, flags), Charsets.US_ASCII)

    @JvmStatic
    fun encode(input: ByteArray, flags: Int): ByteArray = encode(input, 0, input.size, flags)

    @JvmStatic
    fun encode(input: ByteArray, offset: Int, len: Int, flags: Int): ByteArray {
        var enc = if (flags and URL_SAFE != 0) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
        if (flags and NO_PADDING != 0) enc = enc.withoutPadding()
        val raw = enc.encodeToString(input.copyOfRange(offset, offset + len))
        if (flags and NO_WRAP != 0) return raw.toByteArray(Charsets.US_ASCII)
        val nl = if (flags and CRLF != 0) "\r\n" else "\n"
        val out = StringBuilder(raw.length + raw.length / LINE * 2 + 2)
        var i = 0
        while (i < raw.length) {
            out.append(raw, i, minOf(i + LINE, raw.length)).append(nl)
            i += LINE
        }
        return out.toString().toByteArray(Charsets.US_ASCII)
    }
}
