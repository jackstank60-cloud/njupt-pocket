package com.njupt.pocket

/**
 * 校园网入口地址与外部协议配置。
 *
 * 默认使用南邮智慧校园门户与教务系统地址，同时在 PortalWebViewActivity 顶部
 * 提供可编辑地址栏与快捷切换按钮，方便校内直连或手动输入 WebVPN 地址。
 */
object PortalUrls {

    /** 智慧校园门户默认网址（校内外 5G / 校园网均可用，校外自动跳转官方 WebVPN） */
    const val PORTAL_HOME_URL: String = "https://i.njupt.edu.cn/"

    /** 智慧校园门户 i.njupt */
    const val I_PORTAL_URL: String = "https://i.njupt.edu.cn/"

    /** 南邮图书馆（校外需经智慧校园门户 WebVPN 访问） */
    const val LIBRARY_URL: String = "https://i.njupt.edu.cn/"

    /** 南邮本科生院 / 教务处官网 */
    const val JWC_URL: String = "https://jwc.njupt.edu.cn/"

    /** 正方教务系统直连（仅 HTTP 80 端口，需配合 cleartextTrafficPermitted="true"） */
    const val JWXT_CLASSROOM_URL: String = "http://jwxt.njupt.edu.cn/"

    /** 新教务管理系统（仅校园网内网可直连，校外请走门户 i.njupt） */
    const val JWGLXT_HTTPS_URL: String = "http://jwglxt.njupt.edu.cn/"

    /** 兼容引用：智慧校园门户余额入口 */
    const val PORTAL_BALANCE_URL: String = PORTAL_HOME_URL

    /** 支付宝官方包名 */
    const val ALIPAY_PACKAGE: String = "com.eg.android.AlipayGphone"

    /** 支付宝扫一扫 Scheme */
    const val ALIPAY_SCAN_URI: String =
        "alipays://platformapi/startapp?appId=10000007&url=/www/scan.htm"
}
