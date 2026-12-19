package app.luma.twofa

import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class Algorithm { SHA1, SHA256, SHA512 }

internal class Account(
    val name: String,
    val label: String,
    val key: ByteArray,
    val algorithm: Algorithm = Algorithm.SHA1,
    val period: Int = 30,
    val pinned: Boolean = false,
    val id: String = UUID.randomUUID().toString()
) {
    fun withMetadata(name: String = this.name, label: String = this.label, pinned: Boolean = this.pinned) =
        Account(name, label, key, algorithm, period, pinned, id)
    fun sameAs(other: Account) = name == other.name && label == other.label &&
        algorithm == other.algorithm && period == other.period && key.contentEquals(other.key)

    fun valid(): Account {
        require(name.isNotBlank() && name.length <= 160 && label.length <= 160)
        require(name.none(Char::isISOControl) && label.none(Char::isISOControl))
        require(key.size in 1..128 && period in 1..3600)
        return this
    }
}

internal fun base32(input: String): ByteArray {
    require(input.length <= 1024) { "Слишком длинный секретный ключ" }
    val raw = input.filterNot(Char::isWhitespace)
    val part = raw.substringBefore('=')
    val pad = raw.length - part.length
    val expected = when (part.length % 8) { 0 -> 0; 2 -> 6; 4 -> 4; 5 -> 3; 7 -> 1; else -> -1 }
    val error = "Введите корректный ключ Base32"
    require(part.length in 2..205 && expected >= 0 &&
        (pad == 0 || (pad == expected && raw.drop(part.length).all { it == '=' }))) { error }
    val result = ByteArray(part.length * 5 / 8)
    var carry = 0
    var bits = 0
    var position = 0
    for (c in part) {
        val n = when (c) {
            in 'A'..'Z' -> c - 'A'
            in 'a'..'z' -> c - 'a'
            in '2'..'7' -> c - '2' + 26
            else -> throw IllegalArgumentException(error)
        }
        carry = (carry shl 5) or n
        bits += 5
        if (bits >= 8) {
            bits -= 8
            result[position++] = (carry shr bits).toByte()
            carry = carry and ((1 shl bits) - 1)
        }
    }
    require(carry == 0) { error }
    return result
}

private fun unescape(value: String, query: Boolean) =
    URLDecoder.decode(if (query) value else value.replace("+", "%2B"), StandardCharsets.UTF_8.name())

internal fun fromQr(raw: String): Account {
    val unsupported = "Этот QR не содержит поддерживаемый аккаунт TOTP"
    require(raw.length in 1..4096) { unsupported }
    val uri = URI(raw)
    require(uri.scheme.equals("otpauth", true) && uri.rawAuthority.equals("totp", true) &&
        uri.rawFragment == null) { unsupported }
    val path = uri.rawPath.orEmpty().removePrefix("/")
    require(path.isNotBlank() && !path.contains('/')) { unsupported }
    val params = linkedMapOf<String, String>()
    for (param in uri.rawQuery.orEmpty().split('&')) {
        val field = unescape(param.substringBefore('='), true).lowercase(Locale.ROOT)
        if (field !in setOf("issuer", "secret", "digits", "period", "algorithm")) continue
        require(field !in params) { "В QR повторяются параметры" }
        params[field] = unescape(param.substringAfter('=', ""), true)
    }
    require(params["digits"] == null || params["digits"] == "6") { "Поддерживаются только шестизначные коды" }
    val period = params["period"]?.let {
        it.toIntOrNull()?.takeIf { n -> n in 1..3600 } ?: throw IllegalArgumentException("Недопустимый период TOTP")
    } ?: 30
    val algorithm = Algorithm.entries.firstOrNull {
        it.name == (params["algorithm"] ?: "SHA1").uppercase(Locale.ROOT)
    } ?: throw IllegalArgumentException("Алгоритм TOTP не поддерживается")
    val label = unescape(path, false)
    val issuer = params["issuer"]?.trim()?.takeIf(String::isNotEmpty)
        ?: label.substringBefore(':').trim().takeIf { ':' in label }
    val detail = if (issuer == null) "" else label.substringAfter(':').trim()
    val key = base32(params["secret"].orEmpty())
    try {
        return Account(issuer ?: label.trim(), detail.takeUnless { it == issuer }.orEmpty(), key, algorithm, period).valid()
    } catch (e: Exception) {
        key.fill(0)
        throw IllegalArgumentException("Проверьте название и параметры аккаунта")
    }
}

internal fun counter(seconds: Long, period: Int) = Math.floorDiv(seconds, period.toLong())
internal fun remaining(seconds: Long, period: Int) = period - Math.floorMod(seconds, period.toLong()).toInt()

internal fun otp(account: Account, interval: Long, digits: Int = 6): String {
    val mac = Mac.getInstance("Hmac" + account.algorithm.name)
    mac.init(SecretKeySpec(account.key, mac.algorithm))
    val digest = mac.doFinal(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(interval).array())
    val offset = digest.last().toInt() and 15
    val value = ByteBuffer.wrap(digest, offset, Int.SIZE_BYTES).int and Int.MAX_VALUE
    digest.fill(0)
    return (value % if (digits == 8) 100_000_000 else 1_000_000).toString().padStart(digits, '0')
}
