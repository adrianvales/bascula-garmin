package com.adrian.basculagarmin.data

import android.content.Context
import com.adrian.basculagarmin.garmin.GarminTokens
import org.json.JSONArray
import org.json.JSONObject

data class Profile(
    val nick: String = "",
    val heightCm: Int = 0,
    val birthYear: Int = 0,
    val birthMonth: Int = 1,   // 1..12
    val birthDay: Int = 1,
    val male: Boolean = true,
    val activity: Int = 5,     // 1..5
) {
    val isComplete get() = heightCm in 100..230 && birthYear in 1920..2020
}

/** Todo lo que guarda la app (privado de la app, en el móvil). */
class Store(context: Context) {
    private val p = context.getSharedPreferences("bascula", Context.MODE_PRIVATE)

    var measurements: List<Measurement>
        get() = try {
            val a = JSONArray(p.getString("meas", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Measurement(
                    ts = o.getLong("ts"), weight = o.getDouble("weight"), impedance = o.optInt("imp"),
                    fat = o.optDouble("fat", 0.0), water = o.optDouble("water", 0.0), musclePct = o.optDouble("muscle", 0.0),
                    bone = o.optDouble("bone", 0.0), bmr = o.optInt("bmr"), amr = o.optInt("amr"), bmi = o.optDouble("bmi", 0.0),
                    uploaded = o.optBoolean("up"), uploadError = o.optString("err").takeIf { it.isNotBlank() },
                )
            }
        } catch (e: Exception) { emptyList() }
        set(v) {
            val a = JSONArray()
            v.forEach { m ->
                a.put(JSONObject().put("ts", m.ts).put("weight", m.weight).put("imp", m.impedance).put("fat", m.fat)
                    .put("water", m.water).put("muscle", m.musclePct).put("bone", m.bone).put("bmr", m.bmr)
                    .put("amr", m.amr).put("bmi", m.bmi).put("up", m.uploaded).put("err", m.uploadError ?: ""))
            }
            p.edit().putString("meas", a.toString()).apply()
        }

    var profile: Profile
        get() = Profile(
            nick = p.getString("nick", "") ?: "", heightCm = p.getInt("height", 0), birthYear = p.getInt("by", 0),
            birthMonth = p.getInt("bm", 1), birthDay = p.getInt("bd", 1), male = p.getBoolean("male", true),
            activity = p.getInt("act", 5),
        )
        set(v) {
            p.edit().putString("nick", v.nick).putInt("height", v.heightCm).putInt("by", v.birthYear).putInt("bm", v.birthMonth)
                .putInt("bd", v.birthDay).putBoolean("male", v.male).putInt("act", v.activity).apply()
        }

    var tokens: GarminTokens?
        get() = p.getString("tokens", null)?.let { GarminTokens.fromJson(it) }
        set(v) { p.edit().putString("tokens", v?.toJson()).apply() }

    var garminName: String?
        get() = p.getString("gname", null)
        set(v) { p.edit().putString("gname", v).apply() }

    var scaleAddress: String?
        get() = p.getString("addr", null)
        set(v) { p.edit().putString("addr", v).apply() }

    var remoteUid: Long?
        get() = if (p.contains("uid")) p.getLong("uid", 0) else null
        set(v) { p.edit().apply { if (v == null) remove("uid") else putLong("uid", v) }.apply() }

    /** Código de consentimiento del usuario en básculas SBF76/SBF77 (0..9999). */
    var scalePin: Int?
        get() = if (p.contains("pin")) p.getInt("pin", 0) else null
        set(v) { p.edit().apply { if (v == null) remove("pin") else putInt("pin", v) }.apply() }

    var autoUpload: Boolean
        get() = p.getBoolean("auto", true)
        set(v) { p.edit().putBoolean("auto", v).apply() }

    var deleteFromScale: Boolean
        get() = p.getBoolean("del", true)
        set(v) { p.edit().putBoolean("del", v).apply() }
}
