package com.RichardLiu.notionaccounting

import accounting.model.Money
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic examples of the accepted grammar. No captured notifications are used. */
@RunWith(AndroidJUnit4::class)
class PaymentNoticeParserTest {
    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    @Test
    fun parsesExplicitCnyReceiptsInFen() {
        with(PaymentNoticeParser) {
            assertEquals(1230L, parse(wechat, "微信支付", "支付成功，付款金额：￥12.30"))
            assertEquals(1200L, parse(wechat, "微信支付凭证", "付款成功\n支付金额：12元"))
            assertEquals(1L, parse(wechat, "支付凭证", "消费成功 ¥0.01"))
            assertEquals(1990L, parse(alipay, "支付宝", "您已成功付款人民币19.9元。"))
            assertEquals(970L, parse(wechat, "微信支付", "你已成功支付9.70元"))
            assertEquals(960L, parse(wechat, "微信支付", "支付成功，金额：9.60元\n商户名称：示例茶馆"))
            assertEquals(510L, parse(alipay, "支付成功", "￥5.10，收款方：示例便利店"))
            assertEquals(123456L, parse(alipay, "消费成功", "CNY 1,234.56"))
            assertEquals(800L, parse(alipay, "支付宝：付款成功", "金额：8 元"))
            assertEquals(450L, parse(alipay, "支付成功", "实付金额：4.50人民币"))
            assertEquals(Money.MAX, parse(alipay, "付款成功", "人民币 999,999,999,999.99 元"))
        }
    }

    @Test
    fun requiresExactPackageAndPaymentHeading() {
        val body = "付款成功，金额：12元"
        for (pkg in
            listOf(
                "",
                "com.tencent.mm.fake",
                "com.tencent.MM",
                "com.eg.android.alipaygphone",
            )) assertNull(PaymentNoticeParser.parse(pkg, "支付凭证", body))
        for (title in
            listOf(
                "微信",
                "朋友",
                "支付宝",
                "支付成功",
                "付款成功",
                "微信支付 ",
                "微信支付助手",
                "同事群（5）",
                "[2条]微信支付",
                "微信支付：小明",
                "微信\u200B支付",
            )) assertNull(PaymentNoticeParser.parse(wechat, title, body))
        for (title in listOf("微信支付", "商家推广", "朋友", "支付宝群聊", "付款成功送优惠")) assertNull(
            PaymentNoticeParser.parse(alipay, title, body)
        )
    }

    @Test
    fun rejectsIncomingAmbiguousAndForwardedMessages() {
        for (text in
            listOf(
                "金额：12元",
                "已付款12元",
                "付款中12元",
                "未支付成功12元",
                "付款成功了吗 12元",
                "支付失败，金额：12元",
                "朋友：付款成功，12元",
                "[转发]支付成功12元",
                "群聊：支付成功12元",
                "收款成功12元",
                "成功收款12元",
                "到账12元",
                "入账12元",
                "收到红包12元",
                "转账支付成功12元",
                "支付成功12元，退款处理中",
                "退款成功12元",
                "支付成功12元，转账给朋友",
                "支付成功12元，验证码123456",
                "支付成功12元，口令",
                "支付成功12元，点击领取优惠券",
                "支付成功12元，商户：退款",
                "支付成功12元\n商家名称：测试店 2 元",
                "支付成功12元\n商户：测试店\n收款方：测试店",
                "支付成功12元，查看详情",
                "支付成功12元\n收款成功6元",
                "支付成功，原价13元，实付12元",
            )) {
            assertNull(PaymentNoticeParser.parse(wechat, "微信支付", text))
            assertNull(PaymentNoticeParser.parse(alipay, "支付宝", text))
        }
    }

    @Test
    fun neverExtractsPartOfAnInvalidOrForeignAmount() {
        for (amount in
            listOf(
                "",
                "12.30",
                "0元",
                "￥0.00",
                "-12元",
                "¥-12",
                "−￥12",
                "+12元",
                "(12元)",
                "12.345元",
                "¥.50",
                "￥12.",
                "1.2.3元",
                "1,23元",
                "1 2元",
                "1e3元",
                "00012元",
                "1000000000000.00元",
                "99999999999999999999999999元",
                "1元，2元",
                "￥1 ￥2",
                "12美元",
                "12日元",
                "￥12日元",
                "12港元",
                "HKD 12元",
                "JPY ¥12",
                "USD 12",
                "€12",
                "¥12CNY",
                "12元\u200B",
                "￥12\n34",
                "12元\n支付成功12元",
            )) {
            assertNull(PaymentNoticeParser.parse(alipay, "付款成功", amount))
            assertNull(PaymentNoticeParser.parse(wechat, "微信支付", "支付成功，$amount"))
        }
    }

    @Test
    fun rejectsOversizeMessagesBeforeTrimmingOrMatching() {
        val padding = " ".repeat(PaymentNoticeParser.MAX_TEXT_LENGTH)
        assertNull(PaymentNoticeParser.parse(alipay, "付款成功", "1元$padding"))
        assertNull(PaymentNoticeParser.parse(wechat, "微信支付$padding", "付款成功1元"))
        assertNull(PaymentNoticeParser.parse(alipay, "支付成功", "￥" + ",".repeat(100_000)))
    }
}
