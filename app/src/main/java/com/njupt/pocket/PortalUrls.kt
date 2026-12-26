package com.njupt.pocket

/**
 * 校园网入口地址与外部协议配置。
 *
 * 默认使用南邮智慧校园门户与教务系统地址，同时在 PortalWebViewActivity 顶部
 * 提供可编辑地址栏与快捷切换按钮，方便校内直连或手动输入 WebVPN 地址。
 */
object PortalUrls {

    /** 智慧校园门户默认网址（空教室查询与读取校园卡余额均默认从门户进入） */
    const val PORTAL_HOME_URL: String = "https://ehall.njupt.edu.cn/"

    /** 智慧校园门户 i.njupt */
    const val I_PORTAL_URL: String = "https://i.njupt.edu.cn/"

    /** 南邮图书馆 */
    const val LIBRARY_URL: String = "http://lib.njupt.edu.cn/"

    /** 教务系统（HTTP 直连，需配合 usesCleartextTraffic="true"） */
    const val JWXT_CLASSROOM_URL: String = "https://jwxt.njupt.edu.cn/"

    /** 新教务管理系统（HTTPS） */
    const val JWGLXT_HTTPS_URL: String = "https://jwglxt.njupt.edu.cn"

    /** 兼容引用：智慧校园门户余额入口 */
    const val PORTAL_BALANCE_URL: String = PORTAL_HOME_URL

    /** 支付宝官方包名 */
    const val ALIPAY_PACKAGE: String = "com.eg.android.AlipayGphone"

    /** 支付宝扫一扫 Scheme */
    const val ALIPAY_SCAN_URI: String =
        "alipays://platformapi/startapp?appId=10000007&url=/www/scan.htm"
}
