package com.RichardLiu.notionaccounting

import accounting.model.Money

/** Matches a single outgoing CNY receipt. Only the amount in fen leaves this parser. */
internal object PaymentNoticeParser {
    const val MAX_TITLE_LENGTH = 48
    const val MAX_TEXT_LENGTH = 256

    private const val SUCCESS = "付款成功|支付成功|消费成功|成功付款|成功支付"
    private const val CNY = "人民币|CNY|RMB"
    private const val SEPARATOR = """(?:[ \t　]{0,2}[：:，,。！!])?[ \t　\r\n]{0,4}"""
    private val wechatHeadings = setOf("微信支付", "微信支付凭证", "支付凭证")
    private val alipayHeadings = setOf("支付宝", "支付宝支付凭证", "支付凭证", "付款凭证")
    private val alipaySuccess = Regex("""(?:支付宝[：: ]?)?(?:$SUCCESS)""")
    // Accept one labelled merchant line. Never scan free prose for an amount, nor keep the name.
    private val merchantLine =
        Regex("""(?:商家|商户|商户名称|商家名称|收款方)[：:][ \t]{0,2}[\p{L}][\p{L}·（）() -]{0,31}""")
    private val unsafeDetail = Regex("退款|退回|失败|撤销|转账|验证码|口令|优惠|返现|收款成功")

    private fun receiptText(text: String): String {
        val split = text.lastIndexOfAny(charArrayOf('\n', '，', ','))
        if (split < 1) return text
        val detail = text.substring(split + 1).trim()
        if (!merchantLine.matches(detail) || unsafeDetail.containsMatchIn(detail)) return text
        return text.substring(0, split).trimEnd()
    }

    // Match the whole message. Searching for a number or stripping arbitrary
    // punctuation would also accept copied messages, refunds and discount offers.
    private val receipt =
        Regex(
            """(?:(?:您|你)?已?($SUCCESS)$SEPARATOR)?""" +
                """(?:(?:支付金额|付款金额|消费金额|实付金额|实付|金额)$SEPARATOR)?""" +
                """(?:($CNY|[¥￥])[ \t　]{0,2})?""" +
                """((?:0|[1-9][0-9,]{0,14})(?:\.[0-9]{1,2})?)""" +
                """[ \t　]{0,2}(元|$CNY)?[。！!]?"""
        )

    fun parse(source: String, title: String, text: String): Long? {
        if (title.length !in 1..MAX_TITLE_LENGTH || text.length !in 1..MAX_TEXT_LENGTH) return null
        // A WeChat notification can also be a chat. Require the exact payment
        // heading and a complete success statement in its body.
        val app = PaymentApp.from(source) ?: return null
        val successInTitle = app == PaymentApp.ALIPAY && alipaySuccess.matches(title)
        when (app) {
            PaymentApp.WECHAT -> if (title !in wechatHeadings) return null
            PaymentApp.ALIPAY -> if (!successInTitle && title !in alipayHeadings) return null
        }
        val (status, prefix, amount, suffix) =
            receipt.matchEntire(receiptText(text.trim()))?.destructured ?: return null
        if (!successInTitle && status.isEmpty()) return null
        if (prefix.isEmpty() && suffix.isEmpty()) return null
        if (prefix.isNotEmpty() && suffix.isNotEmpty() && suffix != "元") return null
        return Money.parse(amount, "CNY")?.takeIf { it in 1L..Money.MAX }
    }
}
