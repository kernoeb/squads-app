package com.squads.app.calling.signaling

import org.json.JSONObject

/** Android's optString gives the text "null" for a JSON null. The org.json jar of the unit tests does not. */
internal fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name, "")
