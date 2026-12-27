package accounting.sync

/**
 * Decimal lexical form from a JSON number. Trimming only mathematical zeroes keeps 1200.0 JPY valid
 * without accepting or silently rounding 1200.4 JPY.
 */
internal fun wireDecimal(raw: String): String? {
    if (raw.length !in 1..48) return null
    val parts =
        Regex("""^(-?)([0-9]+)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?$""")
            .matchEntire(raw)
            ?.groupValues ?: return null
    val exponent = if (parts[4].isBlank()) 0 else parts[4].toIntOrNull() ?: return null
    if (exponent !in -24..24) return null
    val digits = parts[2] + parts[3]
    val point = parts[2].length + exponent
    val whole =
        (when {
                point <= 0 -> "0"
                point >= digits.length -> digits + "0".repeat(point - digits.length)
                else -> digits.take(point)
            })
            .trimStart('0')
            .ifBlank { "0" }
    val fraction =
        (if (point <= 0) "0".repeat(-point) + digits else digits.drop(point)).trimEnd('0')
    return parts[1] + whole + if (fraction.isEmpty()) "" else ".$fraction"
}
