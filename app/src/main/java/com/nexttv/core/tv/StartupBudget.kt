package com.nexttv.core.tv

/**
 * 每个台的上游接触预算（起播与预热方案 规则 3）。
 *
 * 预算单位是「一次上游接触」：探测和起播都算一次。
 * 第 1 条起播 = 1、换第 2 条 = 2、换第 3 条 = 3，到顶停止；
 * 兜底重试另给 1 次，最多 4 次。到顶之后不再换线、不再跳台，
 * 直接告诉观众「源站繁忙，稍后重试」——以前这个位置会一直换下去，
 * 把一次失败放大成一片失败，最后每个台都弹「所有线路都暂时不可用」。
 */
internal object StartupBudget {
    /** 一个台最多起播几条不同线路。 */
    const val MAX_CONTACTS = 3

    /** 到顶之后仍然允许一次「回到最好那条慢慢等」。 */
    const val FALLBACK_CONTACTS = 1

    /** 这个台上游接触的绝对上限：3 次换线 + 1 次兜底。 */
    fun totalCap(): Int = MAX_CONTACTS + FALLBACK_CONTACTS

    /** 还能不能再换一条新线路。 */
    fun canSwitch(contacts: Int): Boolean = contacts < MAX_CONTACTS

    /** 兜底重试只给一次。 */
    fun canFallback(fallbackUsed: Boolean): Boolean = !fallbackUsed
}