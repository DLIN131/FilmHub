package com.filmhub.core

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.filmhub.core.net.Store

class App : Application() {
    companion object {
        lateinit var instance: App
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Store.init(this)
    }
}

/** 偏好設定 */
object Prefs {
    private val sp: SharedPreferences by lazy {
        App.instance.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    /** 播放速度 */
    var speed: Float
        get() = sp.getFloat("speed", 1f)
        set(value) = sp.edit().putFloat("speed", value).apply()

    /** 上次開啟時的 versionCode，用來判斷「剛更新完」要顯示更新內容 */
    var lastSeenVersion: Int
        get() = sp.getInt("last_seen_version", 0)
        set(value) = sp.edit().putInt("last_seen_version", value).apply()

    /** 使用者選「略過這個版本」的 versionCode，自動檢查時不再提示這一版 */
    var skippedVersion: Int
        get() = sp.getInt("skipped_version", 0)
        set(value) = sp.edit().putInt("skipped_version", value).apply()
}
