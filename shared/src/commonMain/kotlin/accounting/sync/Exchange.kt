package accounting.sync

import accounting.model.*
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import kotlinx.datetime.LocalDate

/**
 * Only download the public file, never send balances, selected currencies, or Notion credentials.
 */
suspend fun referenceRates(client: HttpClient, base: String, currencies: Set<String>): List<Rate> {
    val response = client.get("https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml")
    require(response.status.value == 200) { "暂时无法获取参考汇率" }
    return parseRates(response.bodyAsText(), base, currencies)
}

internal fun parseRates(xml: String, base: String, currencies: Set<String>): List<Rate> {
    val day = Regex("""time=['"]([0-9-]+)['"]""").find(xml)?.groupValues?.get(1)
    val date = LocalDate.parse(requireNotNull(day) { "汇率文件缺少报价日期" })
    val values = mutableMapOf("EUR" to Money.ONE)
    for (match in Regex("""currency=['"]([A-Z]{3})['"]\s+rate=['"]([0-9.]+)['"]""").findAll(xml)) {
        Money.rate(match.groupValues[2])?.let { values[match.groupValues[1]] = it }
    }
    val target = requireNotNull(values[base]) { "暂无该本位币的 ECB 报价，可手动填写" }
    return currencies
        .minus(base)
        .mapNotNull { code ->
            values[code]
                ?.let { Money.cross(it, target) }
                ?.let { Rate(code, base, Quote(it, date, "ECB")) }
        }
        .also { require(it.isNotEmpty()) { "相关币种暂无报价，可手动填写" } }
}
