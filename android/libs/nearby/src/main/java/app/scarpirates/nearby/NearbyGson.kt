package app.scarpirates.nearby

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter

/**
 * Gson configured for nearby-place rows. The [SosCategory] adapter keeps parsing
 * forward-compatible: an unknown future category falls back to
 * [SosCategory.OTHER] instead of throwing on `Enum.valueOf`, because an
 * emergency point must never disappear over a naming change.
 */
object NearbyGson {
    fun create(): Gson = GsonBuilder()
        .registerTypeAdapter(SosCategory::class.java, SosCategoryAdapter())
        .create()

    private class SosCategoryAdapter : TypeAdapter<SosCategory>() {
        override fun read(reader: JsonReader): SosCategory =
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull()
                SosCategory.OTHER
            } else {
                SosCategory.fromWireName(reader.nextString())
            }

        override fun write(writer: JsonWriter, value: SosCategory) {
            writer.value(value.wireName)
        }
    }
}