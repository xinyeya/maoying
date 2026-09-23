package com.xinye.maoying.update

import org.json.JSONObject

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val title: String,
    val changelog: List<String>,
    val forceUpdate: Boolean,
    val sha256: String,
) {
    companion object {
        fun fromJson(json: JSONObject): UpdateInfo {
            val changelogJson = json.optJSONArray("changelog")
            val changelog = buildList {
                if (changelogJson != null) {
                    for (index in 0 until changelogJson.length()) {
                        changelogJson.optString(index).trim()
                            .takeIf { it.isNotBlank() }
                            ?.let(::add)
                    }
                } else {
                    json.optString("changelog").trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }

            return UpdateInfo(
                versionCode = json.getInt("versionCode"),
                versionName = json.getString("versionName").trim(),
                apkUrl = json.getString("apkUrl").trim(),
                title = json.optString("title", "发现新版本").trim().ifBlank { "发现新版本" },
                changelog = changelog,
                forceUpdate = json.optBoolean("forceUpdate", false),
                sha256 = json.optString("sha256").trim().lowercase(),
            )
        }
    }
}
