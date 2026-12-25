package com.zsz.studyassistant.data

import android.content.Context
import android.content.SharedPreferences

/** 拍照和解题偏好，与主题、语言共用 settings。 */
object CapturePrefs {
    private const val PREFS = "settings"
    private const val KEY_SOLVE_DOUBLE = "camera_double_mode"   // 拍照搜题页
    private const val KEY_GRADE_DOUBLE = "grade_double_mode"    // 批改页

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- 用户自定义 Prompt（附加到每次 AI 请求，用于"只给思路/指定语言/更详细…"等个人要求）----
    private const val KEY_CUSTOM_PROMPT = "custom_prompt"
    fun customPrompt(c: Context): String = prefs(c).getString(KEY_CUSTOM_PROMPT, "") ?: ""
    fun setCustomPrompt(c: Context, v: String) =
        prefs(c).edit().putString(KEY_CUSTOM_PROMPT, v).apply()
    // 两种模式都使用 deepseek-flash。保留旧版明确选择的快速模式，缺省和未知值都开启思考。
    private const val KEY_SOLVE_MODEL = "solve_model"
    private const val KEY_V079_DEFAULTS_APPLIED = "v079_defaults_applied"

    /** Apply the release defaults before any screen reads them. The same edit records completion. */
    internal fun applyV079Defaults(settings: SharedPreferences, versionCode: Int) {
        if (versionCode < 166 || settings.getBoolean(KEY_V079_DEFAULTS_APPLIED, false)) return
        settings.edit()
            .remove(KEY_SOLVE_MODEL)
            .remove("theme")
            .remove("theme_color")
            .remove("theme_color_custom")
            .remove("theme_secondary_enabled")
            .remove("theme_secondary_color")
            .remove("theme_secondary_custom")
            .putBoolean(KEY_V079_DEFAULTS_APPLIED, true)
            .apply()
    }

    fun thinkingEnabled(c: Context): Boolean = prefs(c).getString(KEY_SOLVE_MODEL, null) != "flash"
    fun setThinkingEnabled(c: Context, enabled: Boolean) =
        prefs(c).edit().putString(KEY_SOLVE_MODEL, if (enabled) "reasoner" else "flash").apply()
    fun webEnabled(c: Context): Boolean = prefs(c).getBoolean("ai_web_enabled", false)
    fun setWebEnabled(c: Context, value: Boolean) = prefs(c).edit().putBoolean("ai_web_enabled", value).apply()
    /** 拍照搜题页：上次是否为「两张」模式 */
    fun solveDouble(c: Context): Boolean = prefs(c).getBoolean(KEY_SOLVE_DOUBLE, false)

    fun setSolveDouble(c: Context, v: Boolean) =
        prefs(c).edit().putBoolean(KEY_SOLVE_DOUBLE, v).apply()

    private const val KEY_GRADE_TOGGLE = "camera_grade_toggle"   // 拍照页右上角「批改」开关

    /** 拍照页右上角开关：true = 批改模式 */
    fun gradeToggle(c: Context): Boolean = prefs(c).getBoolean(KEY_GRADE_TOGGLE, false)

    fun setGradeToggle(c: Context, v: Boolean) =
        prefs(c).edit().putBoolean(KEY_GRADE_TOGGLE, v).apply()

private const val KEY_AI_CROP_MS = "ai_crop_timeout_ms"   // AI 框选时限（毫秒）
private const val KEY_AI_CROP_ENABLED = "ai_crop_enabled" // 进入框选页时自动运行 AI
private const val KEY_THINK_EXPAND = "think_expand_pref"  // 思考区展开/折叠的全局记忆

    /** 「AI 管理 → AI 切图」开关：自动运行 AI（默认开）；关闭后仍可手动触发 */
    fun aiCropEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_AI_CROP_ENABLED, true)

    fun setAiCropEnabled(c: Context, v: Boolean) =
        prefs(c).edit().putBoolean(KEY_AI_CROP_ENABLED, v).apply()

    /**
     * 思考区的**全局展开 / 折叠记忆**（2026-10-07 用户要求：记住最后一次操作，且**跨题目**一致）。
     * `"auto"` = 用户还没手动切过 → 保持原来的默认观感（生成中展开、历史折叠）；
     * `"open"` / `"closed"` = 用户最后一次点的是「展开思考区」/「折叠思考区」——之后**所有题目的所有气泡**都按它显示。
     */
    fun thinkExpandPref(c: Context): String =
        prefs(c).getString(KEY_THINK_EXPAND, null)?.takeIf { it == "open" || it == "closed" } ?: "auto"

    fun setThinkExpandPref(c: Context, v: String) =
        prefs(c).edit().putString(KEY_THINK_EXPAND, if (v == "open" || v == "closed") v else "auto").apply()

    /** 「通用 → AI 框选时限」：AI 自动框选的等待上限，0 表示不限时；旧设置保留，未设置默认 5s */
    fun aiCropTimeoutMs(c: Context): Long =
        CropWait.normalize(prefs(c).getLong(KEY_AI_CROP_MS, 5000L))

    fun setAiCropTimeoutMs(c: Context, v: Long) =
        prefs(c).edit().putLong(KEY_AI_CROP_MS, CropWait.normalize(v)).apply()

    /** 批改页：上次是否为「两张」模式 */
    fun gradeDouble(c: Context): Boolean = prefs(c).getBoolean(KEY_GRADE_DOUBLE, false)

    fun setGradeDouble(c: Context, v: Boolean) =
        prefs(c).edit().putBoolean(KEY_GRADE_DOUBLE, v).apply()
}
