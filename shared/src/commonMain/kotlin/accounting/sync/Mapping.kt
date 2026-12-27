package accounting.sync

import accounting.model.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal fun obj(vararg pairs: Pair<String, Any?>) = buildJsonObject {
    for ((key, value) in pairs) when (value) {
        null -> Unit
        is JsonElement -> put(key, value)
        is Number -> put(key, value)
        is Boolean -> put(key, value)
        is String -> put(key, value)
        else -> error("不支持的字段格式")
    }
}

internal fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.required(key: String) = requireNotNull(str(key)) { "Notion 没有返回 $key" }

internal fun JsonObject.child(key: String) = get(key) as? JsonObject ?: obj()

internal fun JsonObject.array(key: String) = get(key) as? JsonArray ?: JsonArray(emptyList())

internal fun JsonObject.rich(key: String = "rich_text") =
    array(key).joinToString("") {
        it.jsonObject.str("plain_text") ?: it.jsonObject.child("text").str("content").orEmpty()
    }

internal fun rich(value: String): JsonArray = buildJsonArray {
    var start = 0
    while (start < value.length) {
        var end = minOf(start + 1800, value.length)
        if (value[end - 1].isHighSurrogate() && end < value.length) end--
        add(obj("type" to "text", "text" to obj("content" to value.substring(start, end))))
        start = end
    }
}
    .also { require(it.size <= 100) { "这一条记录超出 Notion 支持的长度" } }

internal val schema =
    linkedMapOf(
        "名称" to "title",
        "类型" to "select",
        "日期" to "date",
        "金额" to "number",
        "币种" to "rich_text",
        "分类" to "rich_text",
        "账户" to "rich_text",
        "转入" to "rich_text",
        "到账金额" to "number",
        "手续费" to "number",
        "备注" to "rich_text",
        "待到账" to "checkbox",
        "已删除" to "checkbox",
        "记录ID" to "rich_text",
        "账本数据" to "rich_text",
    )

internal fun template() = buildJsonObject {
    // The empty database already needs these options when its filtered views are created.
    val labels =
        linkedMapOf(
            "收入" to "green",
            "支出" to "red",
            "转账" to "blue",
            "退款" to "orange",
            "账户" to "purple",
            "计划" to "yellow",
            "期次" to "pink",
            "汇率" to "brown",
            "账本" to "gray",
        )
    schema.forEach { (key, type) ->
        val options =
            when (type) {
                "number" -> obj("format" to "number")
                "select" ->
                    obj(
                        "options" to
                            JsonArray(
                                labels.map { (name, color) ->
                                    obj("name" to name, "color" to color)
                                }
                            )
                    )
                else -> obj()
            }
        put(key, obj(type to options))
    }
    put(
        "本月",
        obj(
            "formula" to
                obj(
                    "expression" to
                        """formatDate(prop("日期"), "YYYY-MM") == formatDate(now(), "YYYY-MM")"""
                )
        ),
    )
}

internal val legacySchema =
    mapOf(
        "Reminder" to "title",
        "Description" to "rich_text",
        "Amount" to "number",
        "Tags" to "select",
        "Real date" to "formula",
        "Date" to "date",
        "Month" to "formula",
        "Week" to "formula",
        "月度总结" to "relation",
        "周度总结" to "relation",
        "月度收入" to "relation",
        "周度收入" to "relation",
    )

/** Stable property identifiers survive a rename. Wire names only matter during first discovery. */
internal data class Fields(val ids: Map<String, String>, val names: Map<String, String>) {
    fun normalize(props: JsonObject) = buildJsonObject {
        for ((label, name) in names) {
            val id = ids[label]
            val value =
                props[name]?.jsonObject
                    ?: props.values.firstOrNull { it.jsonObject.str("id") == id }?.jsonObject
            put(label, requireNotNull(value) { "缺少 $label 字段，请检查模板和读取权限" })
        }
    }

    fun wire(props: JsonObject) =
        JsonObject(props.entries.associate { names.getValue(it.key) to it.value })

    companion object {
        fun read(
            source: JsonObject,
            legacy: Boolean,
            saved: Map<String, String> = emptyMap(),
        ): Fields {
            val props = source.child("properties")
            val ids = mutableMapOf<String, String>()
            val names = mutableMapOf<String, String>()
            for ((label, type) in if (legacy) legacySchema else schema) {
                val known = saved[label]
                val name =
                    if (known != null)
                        props.entries.firstOrNull { it.value.jsonObject.str("id") == known }?.key
                    else label
                val prop = name?.let { props[it]?.jsonObject }
                if (legacy && label !in setOf("Reminder", "Amount")) {
                    if (prop == null) continue
                    if (
                        (type == "relation" || label in setOf("Date", "Month", "Week")) &&
                            prop.str("type") != type
                    )
                        continue
                }
                require(
                    name != null &&
                        prop != null &&
                        (prop.str("type") == type ||
                            legacy && label == "Real date" && prop.str("type") == "date")
                ) {
                    "请检查 $label 字段，应为 $type"
                }
                ids[label] = prop.required("id")
                names[label] = name
            }
            return Fields(ids, names)
        }
    }
}

@Serializable
private data class Payload(
    val book: String,
    val value: Version,
    val currency: String,
    val target: String,
    val fee: String,
    val accountName: String,
    val targetName: String,
    val schema: Int = 2,
)

fun Item.label(): String =
    when (this) {
        is Entry -> direction.label
        is Account -> "账户"
        is Settings -> "账本"
        is Plan -> "计划"
        is Decision -> "期次"
        is Rate -> "汇率"
        is Legacy -> "待核对"
    }

internal fun properties(book: Book, v: Version): JsonObject {
    val item = v.item
    val entry = item as? Entry
    val src = (entry?.account ?: (item as? Plan)?.account)?.let { book.account(it) }
    val dst = entry?.destination?.let { book.account(it) }
    val fee = entry?.feeAccount?.let { book.account(it) }
    val title =
        when (item) {
            is Settings -> "Notion 记账 · v2"
            is Account -> item.name
            is Plan -> item.title
            is Entry -> item.note.ifBlank { item.category }
            is Decision -> item.occurrence
            is Rate -> "${item.currency} → ${item.base}  ${Money.quote(item.quote.rate)}"
            is Legacy -> item.title
        }
    val currency =
        when (item) {
            is Account -> item.currency
            is Plan -> item.currency
            is Settings -> item.base
            is Rate -> item.currency
            else -> src?.currency.orEmpty()
        }
    val amount = entry?.minor ?: (item as? Plan)?.minor ?: (item as? Account)?.opening
    val date =
        entry?.date
            ?: (item as? Plan)?.start
            ?: (item as? Rate)?.quote?.date
            ?: (item as? Account)?.since
    val payload =
        Payload(
            book.settings.bookId,
            v,
            currency,
            dst?.currency.orEmpty(),
            fee?.currency.orEmpty(),
            src?.label.orEmpty(),
            dst?.label.orEmpty(),
        )
    fun field(value: String) = obj("rich_text" to rich(value))
    fun numeric(value: Long?, code: String) =
        obj("number" to (value?.let { format.parseToJsonElement(it.amount(code)) } ?: JsonNull))
    return obj(
        "名称" to obj("title" to rich(title)),
        "类型" to obj("select" to obj("name" to item.label())),
        "日期" to obj("date" to (date?.let { obj("start" to it.toString()) } ?: JsonNull)),
        "金额" to numeric(amount, currency),
        "币种" to field(currency),
        "分类" to field(entry?.category ?: (item as? Plan)?.category.orEmpty()),
        "账户" to field(payload.accountName),
        "转入" to field(payload.targetName),
        "到账金额" to numeric(entry?.received?.takeIf { it > 0 }, payload.target),
        "手续费" to numeric(entry?.fee?.takeIf { it > 0 }, payload.fee),
        "备注" to field(entry?.note.orEmpty()),
        "待到账" to obj("checkbox" to (entry?.pending == true)),
        "已删除" to obj("checkbox" to v.removed),
        "记录ID" to field(item.id),
        "账本数据" to field(format.encodeToString(payload)),
    )
}

internal fun readPage(page: JsonObject, fields: Fields): Remote {
    val props = fields.normalize(page.child("properties"))
    fun text(key: String) = props.child(key).rich()
    val payload = runCatching { format.decodeFromString<Payload>(text("账本数据")) }.getOrNull()
    require(payload != null && payload.schema == 2 && text("记录ID") == payload.value.item.id) {
        "发现无效或不完整的模板行，请恢复该行的记录ID和账本数据"
    }
    val v = payload.value
    val item = v.item
    val edited = page.str("last_edited_time").orEmpty()
    val removed =
        props.child("已删除").required("checkbox").toBooleanStrict() || page.str("in_trash") == "true"
    require(
        props.child("类型").child("select").str("name") == item.label() &&
            payload.currency == text("币种") &&
            text("账户") == payload.accountName &&
            text("转入") == payload.targetName
    ) {
        "请在应用内调整类型、账户或币种，然后重试"
    }
    fun number(key: String, code: String, optional: Boolean = false): Long {
        val raw = props.child(key).str("number")
        if (optional && raw == null) return 0L
        return requireNotNull(raw?.let(::wireDecimal)?.let { Money.parse(it, code) }) {
            "$key 缺失或精度不符，已停止同步"
        }
    }
    val updated =
        if (item is Entry) {
            val day = LocalDate.parse(props.child("日期").child("date").required("start").take(10))
            val amount = number("金额", payload.currency)
            val fee = number("手续费", payload.fee, true)
            require(fee == item.fee && number("到账金额", payload.target, true) == item.received) {
                "请在应用内修改转账到账金额和手续费"
            }
            require(!item.transfer && item.occurrence == null || amount == item.minor) {
                "请在应用中核对转账或计划实收金额"
            }
            item.copy(
                date = day,
                minor = amount,
                note = text("备注"),
                category = text("分类"),
                pending = props.child("待到账").required("checkbox").toBooleanStrict(),
            )
        } else item
    val version =
        if (removed == v.removed && updated == item) v
        else
            Version(
                updated,
                removed,
                operation = "notion:${page.required("id")}:$edited",
                superseded = v.superseded,
            )
    return Remote(page.required("id"), payload.book, version, edited)
}

internal fun legacyPage(page: JsonObject, source: String, fields: Fields): Legacy {
    val p = fields.normalize(page.child("properties"))
    val real = p.child("Real date")
    // Some v1 databases have only a formula date. The manual Date column can also be
    // filled when that formula is empty. A page creation timestamp is not a transaction date.
    val day =
        listOfNotNull(
                real.child("formula").child("date").str("start"),
                real.child("date").str("start"),
                real.child("formula").str("string"),
                p.child("Date").child("date").str("start"),
            )
            .firstNotNullOfOrNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
    return Legacy(
        page.required("id"),
        p.child("Reminder").rich("title"),
        p.child("Amount").str("number")?.let(::wireDecimal).orEmpty(),
        p.child("Tags").child("select").str("name").orEmpty(),
        day,
        p.child("Description").rich(),
        source,
        page.str("last_edited_time").orEmpty(),
    )
}
