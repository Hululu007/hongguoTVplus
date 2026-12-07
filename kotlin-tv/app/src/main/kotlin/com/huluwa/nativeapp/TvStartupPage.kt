// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

/** 电视冷启动可选页面；页面编号与顶部导航保持一致。 */
internal enum class TvStartupPage(val label: String, val tab: Int) {
    HOME("首页", 0),
    FAVORITES("收藏", 3),
    HISTORY("历史", 4);

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.name == raw } ?: HOME
    }
}
