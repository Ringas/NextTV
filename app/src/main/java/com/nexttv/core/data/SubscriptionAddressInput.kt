package com.nexttv.core.data

import java.net.URI

/** Shared validation for QR submissions and the TV editor; transport may require a nonempty URL. */
enum class AddressInputKind { SUBSCRIPTION, PROGRAMME_GUIDE, PLAIN_URL }

fun validateSubscriptionAddress(value: String): String {
    val text = value.trim()
    require(text.length in 1..2048 && text.none { it.isWhitespace() || it.code < 32 })
    val uri = URI(text)
    require(uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawFragment == null)
    require(uri.port == -1 || uri.port in 1..65535)
    return text
}

/** Only the first delimiter before an HTTP scheme separates a name. Commas inside URLs stay intact. */
data class NamedSubscriptionAddress(val name: String, val url: String) {
    val input: String get() = if (name.isBlank()) url else "$name,$url"
}

fun parseNamedSubscriptionAddress(value: String): NamedSubscriptionAddress {
    val input = value.trim()
    if (input.startsWith("http://") || input.startsWith("https://")) return NamedSubscriptionAddress("", validateSubscriptionAddress(input))
    val separator = input.indexOfFirst { it == ',' || it == '，' }
    require(separator >= 0) { "请输入订阅地址，或名称,订阅地址" }
    val name = input.substring(0, separator).trim()
    require(name.length <= 256 && name.none { it.code < 32 }) { "订阅名称无效" }
    return NamedSubscriptionAddress(name, validateSubscriptionAddress(input.substring(separator + 1).trim()))
}

fun normalizeAddressInput(value: String, kind: AddressInputKind, allowEmpty: Boolean = kind == AddressInputKind.PROGRAMME_GUIDE): String {
    if (allowEmpty && kind == AddressInputKind.PROGRAMME_GUIDE && value.isBlank()) return ""
    return if (kind == AddressInputKind.SUBSCRIPTION) parseNamedSubscriptionAddress(value).input else validateSubscriptionAddress(value)
}

internal data class AddressInputLabels(val title: String, val field: String, val confirm: String, val action: String)

internal fun addressInputLabels(kind: AddressInputKind, editing: Boolean): AddressInputLabels = when (kind) {
    AddressInputKind.PROGRAMME_GUIDE -> AddressInputLabels("节目单地址", "XMLTV 节目单地址", "保存并更新", "更新")
    else -> if (editing) AddressInputLabels("编辑订阅", "M3U 订阅地址", "保存并刷新", "保存") else AddressInputLabels("添加订阅", "M3U 订阅地址", "确认添加", "添加")
}