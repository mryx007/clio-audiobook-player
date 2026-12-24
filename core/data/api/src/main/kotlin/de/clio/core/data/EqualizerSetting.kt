package de.clio.core.data

public data class EqualizerSetting(public val bands: List<Int> = List(10) { 0 }) {
  init {
    require(bands.size == 10) { "Equalizer must have exactly 10 bands" }
  }

  public val isFlat: Boolean get() = bands.all { it == 0 }

  public fun serialize(): String = bands.joinToString(",")

  public companion object {
    public val Flat: EqualizerSetting = EqualizerSetting(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0))

    // Sprachklarheit: Dröhnen kappen, Sprach-Präsenz (1-4 kHz) stark hervorheben
    public val VocalClarity: EqualizerSetting = EqualizerSetting(listOf(-12, -12, -9, -6, 0, 5, 9, 9, 0, -4))

    // Dumpfe Aufnahmen aufhellen: Höhen ab 2 kHz stark anheben
    public val TrebleBoost: EqualizerSetting = EqualizerSetting(listOf(-2, -2, -2, -2, -2, 0, 4, 9, 12, 12))

    // Bass-Dröhnen & Rumpeln radikal kappen
    public val BassCut: EqualizerSetting = EqualizerSetting(listOf(-12, -12, -12, -12, -8, -2, 0, 0, 0, 0))

    // Zischlaute und Schärfe dämpfen, Klang wird weicher und wärmer
    public val DeEsser: EqualizerSetting = EqualizerSetting(listOf(0, 0, 3, 4, 2, 0, -4, -11, -12, -10))

    public val Presets: List<EqualizerPreset> = EqualizerPreset.entries

    public val Frequencies: List<String> = listOf(
      "31 Hz", "63 Hz", "125 Hz", "250 Hz", "500 Hz",
      "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz",
    )

    // books that still store the values of an earlier, weaker preset get the current one
    private val LegacyPresets: Map<List<Int>, EqualizerSetting> = mapOf(
      listOf(-8, -6, 0, -3, 0, 4, 7, 6, 2, 0) to VocalClarity,
      listOf(-6, -4, 0, 0, 1, 2, 5, 6, 6, 4) to TrebleBoost,
      listOf(-12, -12, -8, -4, 0, 0, 0, 0, 0, 0) to BassCut,
      listOf(0, 0, 0, 0, 0, 0, -2, -6, -8, -5) to DeEsser,
    )

    public fun fromString(serialized: String?): EqualizerSetting {
      if (serialized.isNullOrBlank()) return Flat
      val parsed = serialized.split(",").mapNotNull { it.trim().toIntOrNull()?.coerceIn(-12, 12) }
      if (parsed.size != 10) return Flat
      return LegacyPresets[parsed] ?: EqualizerSetting(parsed)
    }
  }
}

public enum class EqualizerPreset(public val setting: EqualizerSetting) {
  Flat(EqualizerSetting.Flat),
  VocalClarity(EqualizerSetting.VocalClarity),
  TrebleBoost(EqualizerSetting.TrebleBoost),
  BassCut(EqualizerSetting.BassCut),
  DeEsser(EqualizerSetting.DeEsser),
}
