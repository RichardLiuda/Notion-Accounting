package accounting.model

import kotlin.math.absoluteValue

/**
 * Minor units in the account's currency. A rate is quoted as units of target per one source unit.
 */
object Money {
    const val MAX = 99_999_999_999_999L
    const val ONE = 100_000_000L
    private val zero =
        "BIF CLP DJF GNF ISK JPY KMF KRW PYG RWF UGX VND VUV XAF XOF XPF".split(" ").toSet()
    private val three = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")
    val currencies =
        ("CNY USD HKD JPY EUR GBP AUD CAD SGD TWD KRW MOP CHF NZD AED THB MYR INR PHP IDR VND " +
                "AFN ALL AMD ANG AOA ARS AWG AZN BAM BBD BDT BGN BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD CDF CLP COP CRC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB FJD FKP GEL GHS GIP GMD GNF GTQ GYD HNL HTG HUF ILS IQD IRR ISK JMD JOD KES KGS KHR KMF KPW KWD KYD KZT LAK LBP LKR LRD LSL LYD MAD MDL MGA MKD MMK MNT MRU MUR MVR MWK MXN MZN NAD NGN NIO NOK NPR OMR PAB PEN PGK PKR PLN PYG QAR RON RSD RUB RWF SAR SBD SCR SDG SEK SHP SLE SOS SRD SSP STN SYP SZL TJS TMT TND TOP TRY TTD TZS UAH UGX UYU UZS VES VUV WST XAF XCD XCG XOF XPF YER ZAR ZMW ZWG")
            .split(" ")

    fun digits(currency: String): Int =
        when (currency) {
            in zero -> 0
            in three -> 3
            else -> 2
        }

    private fun factor(places: Int) =
        when (places) {
            0 -> 1L
            2 -> 100L
            3 -> 1_000L
            8 -> ONE
            else -> error("Unsupported precision")
        }

    private fun scaled(text: String, places: Int): Long? {
        val s = text.trim().replace('。', '.').replace('．', '.')
        if (s.isBlank() || s.length > 32 || s.none { it in '0'..'9' } || s.count { it == '.' } > 1)
            return null
        val whole = s.substringBefore('.')
        if (',' in whole && !whole.matches(Regex("[0-9]{1,3}(,[0-9]{3})+"))) return null
        val fraction = s.substringAfter('.', "")
        if (fraction.length > places) return null
        val units = whole.replace(",", "") + fraction.padEnd(places, '0')
        if (units.any { it !in '0'..'9' }) return null
        return units.toLongOrNull()?.takeIf { it <= MAX }
    }

    fun parse(s: String, currency: String): Long? = scaled(s, digits(currency))

    fun rate(s: String): Long? = scaled(s, 8)?.takeIf { it > 0 }

    fun quote(rate: Long): String = decimal(rate, 8, false).trimEnd('0').trimEnd('.')

    fun text(amount: Long, currency: String, grouped: Boolean = true) =
        decimal(amount, digits(currency), grouped)

    private fun decimal(value: Long, places: Int, grouped: Boolean): String {
        val f = factor(places)
        val number = value.absoluteValue
        val whole = (number / f).toString()
        val prefix = if (value < 0) "-" else ""
        val display =
            if (grouped) whole.reversed().chunked(3).joinToString(",").reversed() else whole
        return prefix +
            display +
            if (places == 0) "" else "." + (number % f).toString().padStart(places, '0')
    }

    // Long division in base 10. Avoid both binary floats and overflowing the intermediate product.
    private fun productRatio(value: Long, multiplier: Long, divisor: Long): Long? {
        if (value !in 0..MAX || multiplier !in 1..MAX * 1000 || divisor !in 1..MAX * 1000)
            return null
        var answer = 0L
        var remainder = 0L
        for (digit in value.toString()) {
            val part = remainder * 10 + digit.digitToInt() * multiplier
            answer = answer * 10 + part / divisor
            if (answer > MAX) return null
            remainder = part % divisor
        }
        return (answer + if (remainder * 2 >= divisor) 1 else 0).takeIf { it <= MAX }
    }

    fun convert(value: Long, from: String, to: String, rate: Long?): Long? {
        if (from == to) return value
        if (rate == null || rate !in 1..MAX) return null
        val result =
            productRatio(value.absoluteValue, rate * factor(digits(to)), ONE * factor(digits(from)))
                ?: return null
        return if (value < 0) -result else result
    }

    fun exchange(sent: Long, from: String, received: Long, to: String): Long? {
        if (sent !in 1..MAX || received !in 1..MAX) return null
        return productRatio(received, ONE * factor(digits(from)), sent * factor(digits(to)))
            ?.takeIf { it > 0 }
    }

    fun cross(sourcePerEuro: Long, targetPerEuro: Long) =
        productRatio(targetPerEuro, ONE, sourcePerEuro)?.takeIf { it > 0 }
}

fun Long.amount(currency: String) = Money.text(this, currency, false)
