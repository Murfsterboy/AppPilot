package com.batterysleuth

import android.content.Context

/** User choices, stored in SharedPreferences. */
class Settings(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun b(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun i(k: String, d: Int) = p.getInt(k, d)
    private fun s(k: String) = p.getString(k, "") ?: ""
    private fun put(k: String, v: Any) = p.edit().apply {
        when (v) {
            is Boolean -> putBoolean(k, v)
            is Int -> putInt(k, v)
            else -> putString(k, v.toString())
        }
    }.apply()

    /** Read the battery current every 30 s while the screen is on. */
    var precise: Boolean get() = b("precise", true); set(v) = put("precise", v)
    var drainAlerts: Boolean get() = b("drainAlerts", true); set(v) = put("drainAlerts", v)
    var heatAlerts: Boolean get() = b("heatAlerts", true); set(v) = put("heatAlerts", v)
    var morningReport: Boolean get() = b("morningReport", true); set(v) = put("morningReport", v)
    var reportHour: Int get() = i("reportHour", 8); set(v) = put("reportHour", v)

    var limitOn: Boolean get() = b("limitOn", false); set(v) = put("limitOn", v)
    var limit: Int get() = i("limit", 80); set(v) = put("limit", v)
    var haUrl: String get() = s("haUrl"); set(v) = put("haUrl", v)
    var haToken: String get() = s("haToken"); set(v) = put("haToken", v)
    var haEntity: String get() = s("haEntity"); set(v) = put("haEntity", v)
    var resumeOn: Boolean get() = b("resumeOn", false); set(v) = put("resumeOn", v)
    var resumeLevel: Int get() = i("resumeLevel", 30); set(v) = put("resumeLevel", v)
    /** Switch the plug on whenever the battery is low and we're home, not only after we switched it off. */
    var resumeAtHome: Boolean get() = b("resumeAtHome", false); set(v) = put("resumeAtHome", v)

    /** Overnight charging timed to the next alarm. */
    var smartOvernight: Boolean get() = b("smartOvernight", false); set(v) = put("smartOvernight", v)
    /** Plugging in at or after this hour (until 4 am) counts as overnight. */
    var smartFromHour: Int get() = i("smartFromHour", 21); set(v) = put("smartFromHour", v)

    /** The battery's original capacity in mAh, if the user entered it (0 = detect automatically). */
    var designMah: Int get() = i("designMah", 0); set(v) = put("designMah", v)

    val haConfigured: Boolean
        get() = haUrl.isNotBlank() && haToken.isNotBlank() && haEntity.isNotBlank()
}
