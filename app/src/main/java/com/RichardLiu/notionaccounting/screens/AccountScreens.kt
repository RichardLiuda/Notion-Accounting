package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.codes
import accounting.ui.fetchRates
import kotlinx.datetime.LocalDate

internal fun GlassPage.accountsScreen() {
    val b = s.current
    val base = b.settings.base
    val (total, missing) = b.valuation(s.day)
    val codes = b.accounts.map { it.currency }.distinct()
    fun add() = s.host.open("newAccount", "添加账户", true)
    top("添加账户", "Plus", ::add)
    hero(
        if (missing > 0) "已折算资产" else "总资产估值",
        s.display(total, base),
        "${b.activeAccounts.size} 个可用账户 · ${codes.size} 种货币",
    )
    if (missing > 0) hint("$missing 个外币账户缺少汇率，暂未计入估值。", "orange")
    group {
        line(
            "转账与换汇",
            detail = if (b.activeAccounts.size < 2) "先添加一个转入账户" else "",
            icon = "Swap",
            tone = "green",
        ) {
            if (b.activeAccounts.size < 2) add()
            else s.host.open("transfer/${b.activeAccounts.first().id}", "转账与换汇", true)
        }
        line("汇率", if (missing > 0) "$missing 个缺报价" else "${b.quotes.size} 条", icon = "Chart") {
            s.host.open("rates", "汇率", false)
        }
    }
    section("我的账户")
    paged(b.accounts, "accounts") { accounts ->
        group {
            accounts.forEach { a ->
                val amount = b.balance(a.id)
                val quote = b.quote(a.currency, s.day)
                val estimated = Money.convert(amount, a.currency, base, quote?.rate)
                val detail =
                    when {
                        a.currency == base -> "本位币"
                        estimated == null -> "待折算"
                        else -> "≈ ${s.display(estimated, base)} · ${quote?.date?.chineseDay()}"
                    }
                line(
                    a.name + if (a.hidden) "（已停用）" else "",
                    s.display(amount, a.currency),
                    detail,
                    icon = if (a.name == "现金") "Wallet" else "Card",
                    tone = if (a.hidden) "secondary" else "normal",
                ) {
                    s.host.open("pocket/${a.id}", "账户详情", false)
                }
            }
        }
    }
    action("添加账户", tone = "secondary", icon = "Plus", action = ::add)
    hint("每个账户独立记账。同一张卡持有多种货币时，可按同名、不同币种分别添加。")
}

internal fun GlassPage.accountEditorScreen(id: String) {
    val b = s.current
    val old =
        if (id.isBlank()) null
        else {
            val current = b.accounts.find { it.id == id } ?: return unavailable()
            remember("account") { current }
        }
    val locked = old != null && b.currencyLocked(old.id)
    val f = newDraft {
        mapOf(
            "id" to (old?.id ?: newId()),
            "name" to old?.name.orEmpty(),
            "currency" to (old?.currency ?: b.settings.base),
            "opening" to (old?.let { kotlin.math.abs(it.opening).amount(it.currency) }.orEmpty()),
            "negative" to ((old?.opening ?: 0) < 0).toString(),
            "since" to old?.since?.toString().orEmpty(),
            "hidden" to (old?.hidden == true).toString(),
        )
    }
    val code = f["currency"]
    group {
        input("账户名称", f["name"], "例如 工资卡") { f["name"] = it }
        if (locked) line("币种", code) else picker("币种", code, codes) { f["currency"] = it }
    }
    if (locked) hint("此账户已有流水或计划，币种已锁定。")
    group {
        input("期初余额", f["opening"], "0 $code", "decimal") {
            if (it.startsWith("-")) f.patch("opening" to it.drop(1), "negative" to "true")
            else f["opening"] = it
        }
        toggle("负余额", f.flag("negative"), "适用于信用卡等欠款账户") { f["negative"] = it.toString() }
        dateLine("余额起算日", f["since"], "不限") { f["since"] = it }
    }
    hint("期初余额不计收入。起算日前的流水仅进入历史收支，账户从起算日当天开始累计。")
    if (old != null) {
        toggle("停用账户", f.flag("hidden"), "保留已有余额与流水") { f["hidden"] = it.toString() }
    }
    commitButton(if (old == null) "创建账户" else "保存账户") {
        val initial = f.amount("opening", code, zero = true)
        val account =
            Account(
                id = f["id"],
                name = f["name"].trim(),
                currency = code,
                opening = if (f.flag("negative")) -initial else initial,
                since = f["since"].takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) },
                hidden = f.flag("hidden"),
            )
        require(account.name.isNotBlank() && account.name.length <= 64) { "请输入不超过 64 个字的账户名称" }
        s.save(after = f::discard, success = "账户已保存") { book ->
            require(
                book.accounts.none {
                    it.name == account.name && it.currency == code && it.id != account.id
                }
            ) {
                "同名同币种的账户已存在"
            }
            require(book.documents[account.id]?.effective == old) { "原账户已有改动，请重新打开核对" }
            book.edit(account)
        }
    }
}

internal fun GlassPage.pocketScreen(id: String) {
    val b = s.current
    val account = b.accounts.find { it.id == id } ?: return unavailable()
    val entries = b.entries.filter { it.involves(id) }
    val code = account.currency
    val rate = b.quote(code, s.day)
    val detail =
        if (code == b.settings.base) "本位币"
        else
            rate?.let {
                "1 $code = ${Money.quote(it.rate)} ${b.settings.base} · ${it.date}"
            } ?: "缺少参考汇率"
    hero(account.name, s.display(b.balance(id), code), detail)
    group {
        line("期初余额", s.display(account.opening, code), account.since?.let { "从 $it 起算" }.orEmpty())
        line("编辑账户", icon = "Note") { s.host.open("account/$id", "编辑账户", true) }
        if (!account.hidden) {
            line("转账与换汇", icon = "Swap", tone = "green") {
                if (b.activeAccounts.size > 1) s.host.open("transfer/$id", "转账与换汇", true)
                else s.host.open("newAccount", "添加转入账户", true)
            }
        }
    }
    if (entries.isEmpty()) hint("这个账户暂时还没有流水。") else transactionList(entries)
}

internal fun GlassPage.quotesScreen() {
    val b = s.current
    val base = b.settings.base
    group {
        line("添加手动报价", icon = "Plus") { s.host.open("rate", "添加报价", true) }
        if (!s.demo) {
            line(
                "更新 ECB 参考价",
                detail = if (s.busy) s.progress else "下载欧洲央行公开报价，不上传账户数据",
                icon = "Cloud",
                tone = "green",
                enabled = !s.busy,
            ) {
                s.fetchRates()
            }
        }
    }
    hint("每 1 单位外币折合多少 $base。历史已确认金额保留原折算值，待折算的流水只补同日报价。")
    section("历史报价")
    if (b.quotes.isEmpty()) hint("还没有报价。添加外币账户后，可以手动录入或下载参考价。")
    paged(b.quotes, "quotes") { rows ->
        group {
            for (rate in rows) {
                line(
                    "1 ${rate.currency}",
                    "${Money.quote(rate.quote.rate)} $base",
                    "${rate.quote.date} · ${rate.quote.source}",
                ) {
                    s.host.open("rate/${rate.id}", "编辑报价", true)
                }
            }
        }
    }
}

internal fun GlassPage.quoteEditorScreen(id: String) {
    val b = s.current
    val base = b.settings.base
    val old =
        if (id.isEmpty()) null
        else {
            val current = b.quotes.find { it.id == id } ?: return unavailable()
            remember("quote") { current }
        }
    val f = newDraft {
        mapOf(
            "rate" to old?.quote?.let { Money.quote(it.rate) }.orEmpty(),
            "code" to
                (old?.currency
                    ?: b.accounts.firstOrNull { it.currency != base }?.currency
                    ?: Money.currencies.first { it != base }),
            "date" to (old?.quote?.date ?: s.day).toString(),
        )
    }
    group {
        if (old == null) {
            picker("外币", f["code"], codes.filter { it.first != base }) { f["code"] = it }
            dateLine("报价日", f["date"]) { f["date"] = it }
        } else line("报价日", f["date"])
        input("1 ${f["code"]} =", f["rate"], base, "decimal") { f["rate"] = it }
    }
    hint("请输入折合的 $base 数额。修改报价不会重算已经折算的流水。")
    commitButton("保存汇率") {
        val rate = requireNotNull(Money.rate(f["rate"])) { "请填写大于零的汇率，最多 8 位小数" }
        val next = Rate(f["code"], base, Quote(rate, LocalDate.parse(f["date"])))
        val previous = if (old != null) old else b.documents[next.id]?.effective as? Rate
        fun save() {
            s.save(success = "报价已保存", after = f::discard) { book ->
                require(book.documents[next.id]?.effective == previous) { "报价已有变化，请重新核对" }
                book.addPrices(listOf(next))
            }
        }
        if (old == null && previous != null) {
            confirm(
                "更新已有报价？",
                "${next.quote.date} 已有 ${next.currency} 报价 ${Money.quote(previous.quote.rate)} $base。",
                "更新",
            ) {
                save()
            }
        } else save()
    }
}
