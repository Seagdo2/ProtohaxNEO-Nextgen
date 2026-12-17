package dev.sora.relay.cheat.value

import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive

/**
 * RGB 颜色值（0xRRGGBB），用于 ArrayList 调色板 / 背景颜色等可视化配置。
 */
open class ColorValue(name: String, value: Int) : Value<Int>(name, value) {

    override fun validateValue(value: Int): Boolean = value in 0..0xFFFFFF

    override fun toJson(): JsonElement = JsonPrimitive(String.format("#%06X", value and 0xFFFFFF))

    override fun fromJson(element: JsonElement) {
        if (element.isJsonPrimitive) {
            val primitive = element.asJsonPrimitive
            if (primitive.isNumber) {
                value = primitive.asInt and 0xFFFFFF
            } else {
                val text = primitive.asString.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
                text.toIntOrNull(16)?.let { value = it and 0xFFFFFF }
            }
        }
    }

    override fun fromString(newValue: String) {
        val text = newValue.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        text.toIntOrNull(16)?.let { value = it and 0xFFFFFF }
    }
}
