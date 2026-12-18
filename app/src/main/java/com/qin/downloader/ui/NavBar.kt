package com.qin.downloader.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup.LayoutParams.*
import android.widget.Button
import android.widget.LinearLayout

/** 底部三按钮导航: 首页 / 下载列表 / 设置, 三个界面共用. current: 0首页 1下载列表 2设置 */
object NavBar {
    fun build(activity: Activity, current: Int): LinearLayout {
        val nav = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE); setPadding(8, 8, 8, 8)
        }
        fun btn(label: String, idx: Int, target: Class<*>?) = Button(activity).apply {
            text = label
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(if (idx == current) Color.rgb(15, 118, 110) else Color.rgb(226, 232, 240))
            }
            setTextColor(if (idx == current) Color.WHITE else Color.rgb(30, 41, 59))
            if (target != null) setOnClickListener {
                // 快速切换: 三个界面都保活, 只把目标界面提到前台, 不销毁、不重建
                // (首页的解析结果、输入内容都保留, 切换瞬间完成)
                activity.startActivity(Intent(activity, target).addFlags(
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                activity.overridePendingTransition(0, 0)
            } else isEnabled = false
        }
        nav.addView(btn("首页", 0, if (current == 0) null else MainActivity::class.java), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        nav.addView(btn("下载列表", 1, if (current == 1) null else DownloadsActivity::class.java),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = 8 })
        nav.addView(btn("设置", 2, if (current == 2) null else SettingsActivity::class.java),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = 8 })
        return nav
    }
}
