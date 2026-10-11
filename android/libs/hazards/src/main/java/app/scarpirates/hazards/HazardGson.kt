package app.scarpirates.hazards

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter

/**
 * Gson configured for hazard API objects. A custom [HazardType] adapter keeps
 * parsing forward-compatible: unknown future server types fall back to
 * [HazardType.HAZARD] instead of throwing on `Enum.valueOf`.
 */
object HazardGson {
  fun create(): Gson = GsonBuilder()
    .registerTypeAdapter(HazardType::class.java, HazardTypeAdapter())
    .create()

  private class HazardTypeAdapter : TypeAdapter<HazardType>() {
    override fun read(reader: JsonReader): HazardType =
      if (reader.peek() == JsonToken.NULL) {
        reader.nextNull()
        HazardType.HAZARD
      } else {
        HazardType.fromWire(reader.nextString())
      }

    override fun write(writer: JsonWriter, value: HazardType) {
      writer.value(value.wireName)
    }
  }
}
