package app.dashline.aa

/**
 * What Android Auto's instrument-cluster channel reports. Unlike the Maps notification it carries
 * exact distances, the distance to the destination and the arrival time.
 */
sealed class AaNavigation {
    data class Status(val status: Int) : AaNavigation()
    data class Step(val maneuverType: Int?, val roundaboutExit: Int?, val road: String?, val cue: String?) : AaNavigation()
    data class Position(
        val stepMeters: Int?,
        val stepDisplay: String?,
        val stepUnits: Int?,
        val stepSeconds: Long?,
        val destinationMeters: Int?,
        val destinationDisplay: String?,
        val destinationUnits: Int?,
        val eta: String?,
        val destinationSeconds: Long?,
        val currentRoad: String?,
    ) : AaNavigation()
    data class LegacyTurn(val road: String?, val side: Int?, val event: Int?, val angle: Int?, val number: Int?) : AaNavigation()
    data class LegacyDistance(val meters: Int?, val seconds: Int?, val displayE3: Int?, val units: Int?) : AaNavigation()

    companion object {
        private const val STATUS = 0x8003
        private const val TURN_EVENT = 0x8004
        private const val DISTANCE_EVENT = 0x8005
        private const val STATE = 0x8006
        private const val CURRENT_POSITION = 0x8007

        fun parse(m: AaTransport.Message): AaNavigation? {
            val p = m.proto()
            return when (m.id) {
                STATUS -> Status(p.int(1) ?: 0)
                STATE -> p.messages(1).firstOrNull()?.let { step ->
                    val maneuver = step.message(1)
                    Step(maneuver?.int(1), maneuver?.int(2), step.message(2)?.string(1), step.message(4)?.string(1))
                }
                CURRENT_POSITION -> {
                    val step = p.message(1)
                    val stepDistance = step?.message(1)
                    val dest = p.messages(2).firstOrNull()
                    val destDistance = dest?.message(1)
                    Position(
                        stepDistance?.int(1), stepDistance?.string(2), stepDistance?.int(3), step?.long(2),
                        destDistance?.int(1), destDistance?.string(2), destDistance?.int(3),
                        dest?.string(2), dest?.long(3), p.message(3)?.string(1),
                    )
                }
                TURN_EVENT -> LegacyTurn(p.string(1), p.int(2), p.int(3), p.int(6), p.int(5))
                DISTANCE_EVENT -> LegacyDistance(p.int(1), p.int(2), p.int(3), p.int(4))
                else -> null
            }
        }
    }
}
